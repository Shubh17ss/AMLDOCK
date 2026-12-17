package nz.amldock.email.ses;

import nz.amldock.email.EmailMessage;
import nz.amldock.email.EmailService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.services.sesv2.SesV2Client;
import software.amazon.awssdk.services.sesv2.model.Body;
import software.amazon.awssdk.services.sesv2.model.Content;
import software.amazon.awssdk.services.sesv2.model.Destination;
import software.amazon.awssdk.services.sesv2.model.EmailContent;
import software.amazon.awssdk.services.sesv2.model.LimitExceededException;
import software.amazon.awssdk.services.sesv2.model.Message;
import software.amazon.awssdk.services.sesv2.model.SendEmailRequest;
import software.amazon.awssdk.services.sesv2.model.SendEmailResponse;
import software.amazon.awssdk.services.sesv2.model.TooManyRequestsException;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Sends one already-rendered message through the SES API.
 *
 * <p>The counterpart to {@link SesBulkEmailSender}, and deliberately not built on it. That one
 * names a template SES holds and personalises it per recipient, which is what a hundred deal
 * notifications want. These callers — the login code, the welcome email, a training assignment —
 * arrive with their subject and body already rendered in Java and go to exactly one person, so the
 * templated API would mean provisioning a template for content the caller has already produced.
 *
 * <p>Both parts of the body are sent when both are present, the same multipart/alternative pair
 * {@code SmtpEmailService} builds: a client that will not render HTML still has something to show.
 *
 * <p><strong>Paced, and in two lanes.</strong> Every send takes a token from the instance's
 * {@link SesSendRateLimiter} first: these count against the same SES rate as the bulk mail, and a
 * training assignment to two hundred people would otherwise be two hundred calls in the same
 * second. Urgent messages (sign-in codes) run on their own executor and spend from the reserve, so
 * they never queue behind such a fan-out. If SES throttles anyway — another instance misconfigured,
 * a quota lowered — the send is retried with backoff, because unlike bulk mail there is no outbox
 * to bring it back later.
 *
 * <p><strong>Failures are logged, never thrown.</strong> {@link EmailService} says sends are
 * fire-and-forget, and the login OTP is the reason it matters — an exception here would turn an SES
 * outage or an unverified sender into nobody being able to sign in at all.
 */
public class SesEmailService implements EmailService {

    private static final Logger log = LoggerFactory.getLogger(SesEmailService.class);

    /** Attempts in all when SES throttles a send; the waits between them double from {@link #backoffMs}. */
    static final int MAX_ATTEMPTS = 3;

    /** Waits between attempts, made replaceable so tests need not sleep. */
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private final SesV2Client ses;
    private final String fromAddress;
    private final String fromName;
    private final String replyTo;
    private final String configurationSet;
    private final SesSendRateLimiter limiter;
    private final Executor urgentExecutor;
    private final Executor standardExecutor;
    private final long backoffMs;
    private final Sleeper sleeper;

    public SesEmailService(SesV2Client ses, String fromAddress, String fromName,
                           String replyTo, String configurationSet, SesSendRateLimiter limiter,
                           Executor urgentExecutor, Executor standardExecutor) {
        this(ses, fromAddress, fromName, replyTo, configurationSet, limiter,
                urgentExecutor, standardExecutor, 1000L, Thread::sleep);
    }

    SesEmailService(SesV2Client ses, String fromAddress, String fromName,
                    String replyTo, String configurationSet, SesSendRateLimiter limiter,
                    Executor urgentExecutor, Executor standardExecutor, long backoffMs, Sleeper sleeper) {
        this.ses = ses;
        this.fromAddress = fromAddress;
        this.fromName = fromName;
        this.replyTo = replyTo;
        this.configurationSet = configurationSet;
        this.limiter = limiter;
        this.urgentExecutor = urgentExecutor;
        this.standardExecutor = standardExecutor;
        this.backoffMs = backoffMs;
        this.sleeper = sleeper;
    }

    /**
     * Hands the message to the mail executor for its lane and returns at once — callers on request
     * threads never wait for the sending rate. A full queue drops the message with an error log,
     * the same outcome as a failed send, rather than blocking the caller.
     */
    @Override
    public CompletableFuture<Boolean> send(EmailMessage message) {
        Executor executor = message.isUrgent() ? urgentExecutor : standardExecutor;
        try {
            return CompletableFuture.supplyAsync(() -> sendNow(message), executor);
        } catch (RejectedExecutionException e) {
            log.error("Mail queue full; dropping email to={} subject={}", message.to(), message.subject());
            return CompletableFuture.completedFuture(false);
        }
    }

    /** Waits for the rate, then sends, retrying only what SES throttled. Runs on a mail thread. */
    boolean sendNow(EmailMessage message) {
        SendEmailRequest request;
        try {
            request = buildRequest(message);
        } catch (Exception e) {
            log.error("Could not build email to={} subject={}: {}", message.to(), message.subject(), e.getMessage(), e);
            return false;
        }
        SesSendRateLimiter.Lane lane = message.isUrgent()
                ? SesSendRateLimiter.Lane.URGENT : SesSendRateLimiter.Lane.STANDARD;
        for (int attempt = 1; ; attempt++) {
            try {
                limiter.acquire(1, lane);
                SendEmailResponse response = ses.sendEmail(request);
                log.debug("Sent email via SES to={} subject={} messageId={}",
                        message.to(), message.subject(), response.messageId());
                return true;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.error("Interrupted before sending email to={} subject={}", message.to(), message.subject());
                return false;
            } catch (Exception e) {
                if (isThrottling(e) && attempt < MAX_ATTEMPTS) {
                    long wait = backoffMs << (attempt - 1);
                    log.warn("SES throttled email to={} (attempt {} of {}); retrying in {} ms",
                            message.to(), attempt, MAX_ATTEMPTS, wait);
                    try {
                        sleeper.sleep(wait);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                    continue;
                }
                // Logged at error with the cause: an unverified From address and a sandbox-blocked
                // recipient both land here, and both are answered by the message SES returns.
                log.error("Failed to send email via SES to={} subject={}: {}",
                        message.to(), message.subject(), e.getMessage(), e);
                return false;
            }
        }
    }

    /**
     * Drains the mail pools when the context closes (Spring infers this as the bean's destroy
     * method), so a code or welcome email already queued is still sent on a normal shutdown.
     */
    public void shutdown() {
        for (Executor e : new Executor[] {urgentExecutor, standardExecutor}) {
            if (e instanceof org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor pool) {
                pool.shutdown();
            }
        }
    }

    /** Whether SES refused the call for rate rather than content: worth another try after a wait. */
    static boolean isThrottling(Throwable e) {
        if (e instanceof TooManyRequestsException || e instanceof LimitExceededException) return true;
        if (e instanceof AwsServiceException ase) {
            return ase.isThrottlingException() || ase.statusCode() == 429;
        }
        return false;
    }

    private SendEmailRequest buildRequest(EmailMessage message) {
        Body.Builder body = Body.builder();
        if (message.htmlBody() != null && !message.htmlBody().isBlank()) {
            body.html(utf8(message.htmlBody()));
        }
        if (message.textBody() != null && !message.textBody().isBlank()) {
            body.text(utf8(message.textBody()));
        }

        SendEmailRequest.Builder request = SendEmailRequest.builder()
                .fromEmailAddress(from(message.fromOr(fromAddress)))
                .destination(Destination.builder().toAddresses(message.to()).build())
                .content(EmailContent.builder()
                        .simple(Message.builder()
                                .subject(utf8(message.subject()))
                                .body(body.build())
                                .build())
                        .build());
        String reply = message.replyToOr(replyTo);
        if (reply != null && !reply.isBlank()) {
            request.replyToAddresses(reply);
        }
        if (configurationSet != null && !configurationSet.isBlank()) {
            request.configurationSetName(configurationSet);
        }
        return request.build();
    }

    /** SES wants the charset named explicitly; everything this app renders is UTF-8. */
    private static Content utf8(String data) {
        return Content.builder().data(data == null ? "" : data).charset("UTF-8").build();
    }

    /** Same shape as {@link SesBulkEmailSender}: a bare address unless a display name is set. */
    private String from(String address) {
        if (fromName == null || fromName.isBlank()) return address;
        return fromName + " <" + address + ">";
    }
}

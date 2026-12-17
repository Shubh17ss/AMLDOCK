package nz.amldock.email;

import com.fasterxml.jackson.databind.ObjectMapper;
import nz.amldock.email.ses.SesBulkEmailSender;
import nz.amldock.email.ses.SesEmailService;
import nz.amldock.email.ses.SesRateProperties;
import nz.amldock.email.ses.SesSendRateLimiter;
import nz.amldock.email.ses.SesTemplateProvisioner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.PropertySource;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import software.amazon.awssdk.services.sesv2.model.SendQuota;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sesv2.SesV2Client;

@Configuration
@EnableAsync
// The SES sending limits (amldock.ses.*), in a tracked file at the lowest precedence: yml and
// environment variables override it, and the CI-built jar has it even though application.yml is not.
@PropertySource("classpath:ses-sending.properties")
public class EmailConfig {

    private static final Logger log = LoggerFactory.getLogger(EmailConfig.class);

    // Binds the canonical amldock.mail.* properties (application.yml), which themselves resolve
    // from MAIL_ENABLED / MAIL_FROM / MAIL_FROM_NAME / MAIL_REPLY_TO with a fallback.
    //
    // These used to read the bare env-var names, which meant a From address set in the yml was
    // never picked up and every message went out as noreply@amldock.local — fatal against SES,
    // which rejects an unverified sender. Exactly the bug StorageConfig already documents for the
    // AWS credentials; same shape, same fix. Reading the property rather than the variable keeps
    // both routes working, because the property is defined in terms of the variable.

    /**
     * How a single rendered message leaves the box: the login OTP, the welcome email, a training
     * assignment.
     *
     * <p>Follows {@code amldock.notifications.transport}, the same property that chooses the bulk
     * transport, so one setting governs all outbound mail rather than transactional and bulk
     * drifting onto different providers. The dev profile pins it to smtp, which is what keeps a
     * local run in Mailpit.
     *
     * <p>{@code amldock.mail.enabled} stays the master switch and is checked first: turning mail
     * off turns all of it off, whatever transport is named.
     *
     * <p>Falls back to logging rather than failing startup, matching {@link #bulkEmailSender}: a
     * misconfigured transport should cost email, not the whole application. That fallback is also
     * why the SES branch tests the client rather than the property — {@link #sesV2Client} is
     * conditional on the same value, so under any other transport the bean does not exist.
     */
    @Bean
    public EmailService emailService(
            @Value("${amldock.mail.enabled:false}") boolean enabled,
            @Value("${amldock.notifications.transport:ses}") String transport,
            @Value("${amldock.mail.from:noreply@amldock.local}") String fromAddress,
            @Value("${amldock.mail.from-name:AMLDOCK}") String fromName,
            @Value("${amldock.mail.reply-to:}") String replyTo,
            @Value("${amldock.notifications.configuration-set:}") String configurationSet,
            @Value("${MAIL_LOG_BODIES:false}") boolean logBodies,
            ObjectProvider<SesV2Client> ses,
            ObjectProvider<JavaMailSender> sender,
            ObjectProvider<SesSendRateLimiter> limiter) {

        if (!enabled) {
            return new LoggingEmailService(logBodies);
        }

        if ("ses".equalsIgnoreCase(transport)) {
            SesV2Client client = ses.getIfAvailable();
            SesSendRateLimiter rate = limiter.getIfAvailable();
            if (client != null && rate != null) {
                // The service's own pools, not beans: another Executor bean would change which
                // executor Spring picks for @Async elsewhere. SesEmailService.shutdown drains them
                // when the context closes (an inferred destroy method).
                return new SesEmailService(client, fromAddress, fromName, replyTo, configurationSet,
                        rate, urgentMailPool(), standardMailPool());
            }
            return new LoggingEmailService(logBodies);
        }

        JavaMailSender mailSender = sender.getIfAvailable();
        if (mailSender == null) {
            return new LoggingEmailService(logBodies);
        }
        return new SmtpEmailService(mailSender, fromAddress, fromName, replyTo);
    }

    /**
     * The SES client, built only when SES is the chosen transport.
     *
     * <p>Reuses the {@code AwsCredentialsProvider} bean from
     * {@link nz.amldock.document.storage.StorageConfig} and the same {@code amldock.s3.region},
     * exactly as {@link nz.amldock.document.ocr.TextractConfig} does — one place to change
     * credentials, and no second copy of the region to drift.
     */
    @Bean
    @ConditionalOnProperty(name = "amldock.notifications.transport", havingValue = "ses",
                           matchIfMissing = true)
    public SesV2Client sesV2Client(AwsCredentialsProvider credentials,
                                   @Value("${amldock.s3.region:ap-southeast-2}") String region) {
        return SesV2Client.builder()
                .region(Region.of(region))
                .credentialsProvider(credentials)
                .build();
    }

    /**
     * This instance's share of the SES sending rate, from {@code amldock.ses.*}. Every number is a
     * property — a quota raised by AWS, or more instances, is a config change and a restart. Invalid
     * values fail startup rather than quietly sending too fast or never at all.
     */
    @Bean
    @ConditionalOnProperty(name = "amldock.notifications.transport", havingValue = "ses",
                           matchIfMissing = true)
    public SesRateProperties sesRateProperties(
            @Value("${amldock.ses.account-max-send-rate}") double accountMaxSendRate,
            @Value("${amldock.ses.instance-count}") int instanceCount,
            @Value("${amldock.ses.urgent-reserve}") int urgentReserve,
            @Value("${amldock.ses.urgent-max-wait-ms}") long urgentMaxWaitMs,
            @Value("${amldock.ses.account-max-24h-send}") long accountMax24hSend) {
        return new SesRateProperties(accountMaxSendRate, instanceCount, urgentReserve,
                urgentMaxWaitMs, accountMax24hSend);
    }

    /**
     * The one gate every SES call on this instance passes through — bulk and single, every thread.
     * See {@link SesSendRateLimiter}.
     */
    @Bean
    @ConditionalOnProperty(name = "amldock.notifications.transport", havingValue = "ses",
                           matchIfMissing = true)
    public SesSendRateLimiter sesSendRateLimiter(SesRateProperties props) {
        return new SesSendRateLimiter(props);
    }

    /**
     * Sign-in codes, on threads of their own so they never queue behind ordinary mail. Two is
     * plenty: each send waits at most {@code urgent-max-wait-ms} for the rate.
     */
    static ThreadPoolTaskExecutor urgentMailPool() {
        return mailPool("mail-urgent-", 2, 500);
    }

    /**
     * Every other single message: welcome, training, notices. Its threads wait on the sending rate,
     * so a large fan-out drains at the rate rather than all at once. The queue is bounded; when it
     * is full a send is dropped with an error log (SesEmailService), never run on the caller's —
     * a request — thread.
     */
    static ThreadPoolTaskExecutor standardMailPool() {
        return mailPool("mail-", 4, 2000);
    }

    private static ThreadPoolTaskExecutor mailPool(String prefix, int threads, int queue) {
        ThreadPoolTaskExecutor ex = new ThreadPoolTaskExecutor();
        ex.setCorePoolSize(threads);
        ex.setMaxPoolSize(threads);
        ex.setQueueCapacity(queue);
        ex.setThreadNamePrefix(prefix);
        ex.setWaitForTasksToCompleteOnShutdown(true);
        ex.setAwaitTerminationSeconds(30);
        ex.initialize();
        return ex;
    }

    /**
     * Says at startup what rate this instance will send at, and checks it against what AWS actually
     * granted. Only a check: the properties stay in charge, and a lower account rate is a WARN for
     * whoever set them. A missing {@code ses:GetAccount} permission costs only the check.
     */
    @Bean
    @ConditionalOnProperty(name = "amldock.notifications.transport", havingValue = "ses",
                           matchIfMissing = true)
    public ApplicationRunner sesRateReport(SesRateProperties props, ObjectProvider<SesV2Client> ses) {
        return args -> {
            log.info("SES sending rate: {}/s for the account over {} instance(s) = {}/s here;"
                            + " {} reserved for sign-in codes; bulk calls carry up to {} recipients;"
                            + " daily quota {}",
                    props.accountMaxSendRate(), props.instanceCount(),
                    String.format("%.2f", props.perInstanceRate()), props.urgentReserve(),
                    props.standardChunkSize(), props.accountMax24hSend());
            SesV2Client client = ses.getIfAvailable();
            if (client == null) return;
            try {
                SendQuota quota = client.getAccount(r -> { }).sendQuota();
                if (quota == null) return;
                log.info("SES account reports {}/s and {} per day; {} sent in the last 24 hours",
                        quota.maxSendRate(), quota.max24HourSend(), quota.sentLast24Hours());
                if (quota.maxSendRate() != null && quota.maxSendRate() < props.accountMaxSendRate()) {
                    log.warn("amldock.ses.account-max-send-rate is {}/s but AWS grants this account {}/s"
                                    + " — lower SES_ACCOUNT_MAX_SEND_RATE or sends will be throttled",
                            props.accountMaxSendRate(), quota.maxSendRate());
                }
                if (quota.max24HourSend() != null && quota.max24HourSend() < props.accountMax24hSend()) {
                    log.warn("amldock.ses.account-max-24h-send is {} but AWS grants this account {} per day",
                            props.accountMax24hSend(), quota.max24HourSend());
                }
            } catch (Exception e) {
                log.debug("Could not read the SES account quota to check the configured rate: {}", e.toString());
            }
        };
    }

    /**
     * Chooses how bulk deal notifications leave the box.
     *
     * <p>Three transports rather than two, because the dev story matters: Mailpit cannot receive an
     * SES API call, and losing the local inbox would cost more than the extra implementation. All
     * three render from the same {@code resources/email-templates} files, so what a developer sees
     * in Mailpit is what ships.
     *
     * <ul>
     *   <li>{@code ses}  — production. Personalised entries in one API call, per-entry statuses.
     *   <li>{@code smtp} — dev. One message per recipient to Mailpit, same per-entry outcomes.
     *   <li>{@code log}  — neither available. Logs and reports success so the queue still drains.
     * </ul>
     *
     * <p>An unset or unknown value falls back to logging rather than failing startup: a
     * misconfigured transport should cost notifications, not the whole application.
     */
    @Bean
    public BulkEmailSender bulkEmailSender(
            @Value("${amldock.notifications.transport:ses}") String transport,
            @Value("${amldock.mail.from:noreply@amldock.local}") String fromAddress,
            @Value("${amldock.mail.from-name:AMLDOCK}") String fromName,
            @Value("${amldock.mail.reply-to:}") String replyTo,
            @Value("${amldock.notifications.configuration-set:}") String configurationSet,
            EmailTemplateStore templates,
            ObjectMapper json,
            ObjectProvider<SesV2Client> ses,
            ObjectProvider<JavaMailSender> mail,
            ObjectProvider<SesSendRateLimiter> limiter,
            ObjectProvider<SesRateProperties> rate) {

        if ("ses".equalsIgnoreCase(transport)) {
            SesV2Client client = ses.getIfAvailable();
            SesSendRateLimiter gate = limiter.getIfAvailable();
            SesRateProperties props = rate.getIfAvailable();
            if (client != null && gate != null && props != null) {
                return new SesBulkEmailSender(client, json, fromAddress, fromName, replyTo,
                        configurationSet, gate, props.standardChunkSize());
            }
            return new LoggingBulkEmailSender(templates);
        }

        if ("smtp".equalsIgnoreCase(transport)) {
            JavaMailSender mailSender = mail.getIfAvailable();
            if (mailSender != null) {
                return new SmtpBulkEmailSender(
                        mailSender, templates, fromAddress, fromName, replyTo);
            }
        }

        return new LoggingBulkEmailSender(templates);
    }

    /**
     * Keeps SES templates in step with the repo. Only when SES is actually the transport — there is
     * nothing to provision otherwise, and a dev machine should not need SES permissions to boot.
     */
    @Bean
    @ConditionalOnProperty(name = "amldock.notifications.provision-templates",
                           havingValue = "true", matchIfMissing = true)
    public ApplicationRunner sesTemplateProvisioner(
            @Value("${amldock.notifications.transport:ses}") String transport,
            EmailTemplateStore templates,
            ObjectProvider<SesV2Client> ses) {
        SesV2Client client = "ses".equalsIgnoreCase(transport) ? ses.getIfAvailable() : null;
        if (client == null) {
            return args -> { /* not sending through SES; nothing to provision */ };
        }
        return new SesTemplateProvisioner(client, templates);
    }
}

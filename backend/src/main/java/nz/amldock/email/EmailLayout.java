package nz.amldock.email;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * The one look AMLDOCK's account emails share: a blue heading and ink body text, centred on a white
 * card. No images.
 *
 * <p>Built from tables with inline styles because that is what email clients render — Outlook
 * ignores most of CSS and Gmail drops {@code <style>} blocks. Colours are the app's own: the blue
 * is {@code --cl-blue} and the ink {@code --cl-ink} in frontend/src/styles/theme-vars.css.
 *
 * <p>Callers pass HTML they have already escaped — see {@link #escape}.
 */
public final class EmailLayout {

    public static final String BLUE = "#1B5FE3";
    public static final String INK = "#242C3C";
    private static final String PAGE_BG = "#F3F5F9";
    private static final String CODE_BG = "#EEF3FD";
    private static final String FONT = "-apple-system, 'Segoe UI', Roboto, Helvetica, Arial, sans-serif";

    /** Where the web app serves the logo (frontend/public/email), for emails already sent. */
    private static final String LOGO_PATH = "/email/amldock-logo.png";

    private static final DateTimeFormatter EXPIRY =
            DateTimeFormatter.ofPattern("h:mm a 'on' d MMMM yyyy", Locale.ENGLISH);

    private EmailLayout() {}

    /**
     * The logo's absolute URL. No email shows it any more. The bulk senders still supply it because
     * SES keeps its own copy of their templates, replaced at boot, and drops a message whose
     * template names a value it was not given. Remove once a release without it has been deployed.
     */
    public static String logoUrl(String appBaseUrl) {
        String base = appBaseUrl.endsWith("/") ? appBaseUrl.substring(0, appBaseUrl.length() - 1) : appBaseUrl;
        return base + LOGO_PATH;
    }

    /** A whole email: the heading and the body, centred on a card. */
    public static String page(String heading, String bodyHtml) {
        return """
                <!doctype html>
                <html><body style="margin:0; padding:0; background:%s;">
                <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" style="background:%s;">
                  <tr><td align="center" style="padding:32px 16px;">
                    <table role="presentation" width="520" cellpadding="0" cellspacing="0"
                           style="max-width:520px; width:100%%; background:#ffffff; border-radius:14px;">
                      <tr><td align="center" style="padding:32px; font-family:%s; color:%s; font-size:15px; line-height:1.55; text-align:center;">
                        <h1 style="margin:0 0 16px 0; font-size:22px; font-weight:700; color:%s;">%s</h1>
                        %s
                        <p style="margin:28px 0 0 0; font-size:12px; color:%s; opacity:0.6;">&mdash; AMLDOCK</p>
                      </td></tr>
                    </table>
                  </td></tr>
                </table>
                </body></html>
                """.formatted(PAGE_BG, PAGE_BG, FONT, INK, BLUE, heading, bodyHtml, INK);
    }

    /** A paragraph of body text. */
    public static String paragraph(String html) {
        return "<p style=\"margin:0 0 14px 0; color:" + INK + "; text-align:center;\">" + html + "</p>";
    }

    /** Smaller print — expiry notes, "if this wasn't you". */
    public static String finePrint(String html) {
        return "<p style=\"margin:18px 0 0 0; font-size:13px; color:" + INK + "; opacity:0.7; text-align:center;\">"
                + html + "</p>";
    }

    /** The one action in an email, as a blue button. */
    public static String button(String href, String label) {
        return """
                <table role="presentation" cellpadding="0" cellspacing="0" align="center" style="margin:22px auto;">
                  <tr><td align="center" style="border-radius:8px; background:%s;">
                    <a href="%s" style="display:inline-block; padding:12px 26px; font-size:15px; font-weight:600; color:#ffffff; text-decoration:none; border-radius:8px;">%s</a>
                  </td></tr>
                </table>
                """.formatted(BLUE, escape(href), label);
    }

    /** A one-time code: large, spaced, in blue on a light blue panel. */
    public static String code(String code) {
        return """
                <table role="presentation" cellpadding="0" cellspacing="0" align="center" style="margin:20px auto;">
                  <tr><td align="center" style="background:%s; border-radius:10px; padding:14px 26px;
                       font-family:'SFMono-Regular', Menlo, Consolas, monospace; font-size:30px; font-weight:800;
                       letter-spacing:8px; color:%s;">%s</td></tr>
                </table>
                """.formatted(CODE_BG, BLUE, escape(code));
    }

    /**
     * When a link stops working, in words. NZ and AU are the only countries a firm can be in, and
     * {@code country} (an ISO code) decides the time zone it is written in.
     */
    static String expiry(Instant at, String country) {
        boolean au = "AU".equals(country);
        ZoneId zone = ZoneId.of(au ? "Australia/Sydney" : "Pacific/Auckland");
        return EXPIRY.format(at.atZone(zone)).replace("AM", "am").replace("PM", "pm")
                + (au ? " (Sydney time)" : " (New Zealand time)");
    }

    /** For a value that reaches the subject header or reads as one line of text: no line breaks. */
    static String oneLine(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").trim();
    }

    /** HTML-escapes a value from outside the email — a name, an address, a role. */
    public static String escape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}

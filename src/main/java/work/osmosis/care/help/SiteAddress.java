package work.osmosis.care.help;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The app's own address, for links in notifications and as the push sender's contact: the setting
 * {@code care.site-url} when given, otherwise {@code https://care.<the site's domain>}.
 */
@Component
public class SiteAddress {

    private final String url;

    public SiteAddress(@Value("${care.site-url:}") String url,
                       @Value("${osmosis.auth.domain:${BASE_DOMAIN:}}") String domain) {
        String u = !url.isBlank() ? url : domain.isBlank() ? "" : "https://care." + domain;
        this.url = u.endsWith("/") ? u.substring(0, u.length() - 1) : u;
    }

    /** Without a trailing slash; empty when neither the address nor the domain is set. */
    public String url() {
        return url;
    }
}

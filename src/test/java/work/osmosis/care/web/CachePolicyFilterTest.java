package work.osmosis.care.web;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * A file asked for with the release in its address is kept for a year only when it is actually sent: a redirect,
 * a refusal or an error kept that long would stand in for the file on the phone until the next release.
 */
class CachePolicyFilterTest {

    private static String cacheControl(FilterChain chain) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/app.js");
        request.setParameter("v", "v9");
        MockHttpServletResponse response = new MockHttpServletResponse();
        new CachePolicyConfig.CachePolicyFilter().doFilter(request, response, chain);
        return response.getHeader("Cache-Control");
    }

    @Test
    void aSentFileIsKept() throws Exception {
        assertThat(cacheControl((q, s) -> ((HttpServletResponse) s).setStatus(200)))
                .isEqualTo(CachePolicyConfig.KEEP);
        assertThat(cacheControl((q, s) -> ((HttpServletResponse) s).setStatus(304)))
                .isEqualTo(CachePolicyConfig.KEEP);
    }

    @Test
    void aRedirectARefusalOrAnErrorIsNeverKept() throws Exception {
        FilterChain[] answers = {
            (q, s) -> ((HttpServletResponse) s).sendRedirect("https://auth.example.test/"),
            (q, s) -> ((HttpServletResponse) s).setStatus(302),
            (q, s) -> ((HttpServletResponse) s).sendError(403),
            (q, s) -> ((HttpServletResponse) s).sendError(404, "Not here"),
            (q, s) -> ((HttpServletResponse) s).setStatus(500),
        };
        for (FilterChain answer : answers) {
            assertThat(cacheControl(answer)).isEqualTo("no-store");
        }
    }
}

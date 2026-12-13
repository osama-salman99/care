package work.osmosis.care.help;

import eu.osmosis.auth.core.SsoCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Puts a product that is running low on Cart's shopping list, on the list named in
 * {@code care.cart.list} (made the first time). Cart sits behind the same login wall, and Care only ever
 * calls it while someone is using Care, so it passes on that person's own login cookie (and nothing else):
 * Cart asks the sign-in service about it as it does for any visit. Changes also carry Cart's own CSRF token,
 * which belongs to the session the first request opens.
 */
@Component
public class CartClient {

    private final String base;
    private final Path portFile;
    private final String listName;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public CartClient(@Value("${care.cart.url}") String base,
                      @Value("${care.cart.list}") String listName,
                      @Value("${care.cart.port-file:}") String portFile) {
        this.base = base;
        this.portFile = Path.of(portFile);
        this.listName = listName;
    }

    public String listName() { return listName; }

    /** Cart may run as two copies that take turns; then a file says which port serves (care.cart.port-file), read each time. */
    private String base() {
        try {
            return "http://127.0.0.1:" + Integer.parseInt(Files.readString(portFile).trim());
        } catch (Exception e) {
            return base;
        }
    }

    /** Only the login cookie of the person using Care goes to Cart, never their other cookies. */
    private static String login(String sso) {
        if (sso == null || sso.isBlank() || sso.contains(";")) {
            throw new IllegalStateException("No login to pass on to Cart");
        }
        return SsoCookie.NAME + "=" + sso;
    }

    /** Adds {title, note} to Cart's list as the person whose login cookie {@code sso} is; throws when Cart can't be reached or refuses. */
    public void add(String sso, String title, String note) throws Exception {
        String cookie = login(sso);
        HttpResponse<String> csrfRes = send(HttpRequest.newBuilder(URI.create(base() + "/api/csrf")).header("Cookie", cookie).GET(), "the token");
        String session = csrfRes.headers().allValues("Set-Cookie").stream()
                .map(c -> c.split(";", 2)[0]).filter(c -> c.startsWith("JSESSIONID=")).findFirst().orElse(null);
        if (session != null) {
            cookie += "; " + session;
        }
        JsonNode csrf = json.readTree(csrfRes.body());
        String header = csrf.path("headerName").asString();
        String token = csrf.path("token").asString();

        JsonNode cart = json.readTree(send(get("/api/cart", cookie), "the lists").body());
        Long list = find(cart);
        if (list == null) {
            cart = json.readTree(send(post("/api/categories", cookie, header, token, Map.of("name", listName)), "a new list").body());
            list = find(cart);
            if (list == null) {
                throw new IllegalStateException("Cart did not make the " + listName + " list");
            }
        }
        Map<String, Object> item = note == null ? Map.of("title", title, "categoryId", list)
                : Map.of("title", title, "categoryId", list, "note", note);
        send(post("/api/items", cookie, header, token, item), "the item");
    }

    /** Item names in Cart, lower-cased: what is still to buy, and what was bought and isn't on a list again. */
    public record Shopping(Set<String> open, Set<String> bought) {}

    /** What Cart holds, on any list, as the person whose login cookie {@code sso} is; throws when Cart can't be reached or refuses. */
    public Shopping shopping(String sso) throws Exception {
        String cookie = login(sso);
        Set<String> open = new HashSet<>();
        Set<String> bought = new HashSet<>();
        for (JsonNode i : json.readTree(send(get("/api/cart", cookie), "the lists").body()).path("items")) {
            String title = i.path("title").asString().toLowerCase();
            if (i.path("checkedAt").isNull() || i.path("checkedAt").isMissingNode()) {
                open.add(title);
            } else {
                bought.add(title);
            }
        }
        bought.removeAll(open);
        return new Shopping(open, bought);
    }

    private Long find(JsonNode cart) {
        for (JsonNode c : cart.path("categories")) {
            if (c.path("name").asString().equalsIgnoreCase(listName)) {
                return c.path("id").asLong();
            }
        }
        return null;
    }

    private HttpRequest.Builder get(String path, String cookie) {
        return HttpRequest.newBuilder(URI.create(base() + path)).header("Cookie", cookie).GET();
    }

    private HttpRequest.Builder post(String path, String cookie, String header, String token, Object body) {
        return HttpRequest.newBuilder(URI.create(base() + path)).header("Cookie", cookie).header(header, token)
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
    }

    private HttpResponse<String> send(HttpRequest.Builder req, String what) throws Exception {
        HttpResponse<String> res = http.send(req.timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) {
            throw new IllegalStateException("Cart answered " + res.statusCode() + " for " + what);
        }
        return res;
    }
}

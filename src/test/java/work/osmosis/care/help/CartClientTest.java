package work.osmosis.care.help;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import eu.osmosis.auth.core.SsoCookie;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CartClientTest {

    /** A made-up login cookie value, as the person using Care sent it. */
    static final String LOGIN = "b3duZXI6NDEwMjQ0NDgwMDpmYWtl";

    @Test
    void asksTheCopyOfCartThatIsServing(@TempDir Path dir) throws Exception {
        // The configured port answers nothing; the copy named in the deployer's port file holds the list.
        HttpServer serving = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serving.createContext("/api/cart", x -> {
            byte[] body = "{\"items\":[{\"title\":\"Argan hair oil\",\"checkedAt\":null}]}".getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(200, body.length);
            x.getResponseBody().write(body);
            x.close();
        });
        serving.start();
        try {
            Path portFile = Files.writeString(dir.resolve("cart.port"), serving.getAddress().getPort() + "\n");
            CartClient cart = new CartClient("http://127.0.0.1:1", "Care", portFile.toString());
            assertThat(cart.shopping(LOGIN).open()).containsExactly("argan hair oil");
        } finally {
            serving.stop(0);
        }
    }

    /**
     * Care holds no signing key: it passes on the login cookie of the person using it, and nothing else, and
     * Cart's wall asks the sign-in service about it. This fake Cart lets only that one login in, wants exactly
     * that cookie (plus Cart's own session) and Cart's CSRF token on the changes.
     */
    @Test
    void addsAsThePersonUsingCareWithOnlyTheirLogin(@TempDir Path dir) throws Exception {
        List<String> calls = new CopyOnWriteArrayList<>();
        List<String> bodies = new CopyOnWriteArrayList<>();
        HttpServer cart = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String[] lists = {"[]"};
        cart.createContext("/", x -> {
            String route = x.getRequestMethod() + " " + x.getRequestURI().getPath();
            calls.add(route);
            String cookies = String.valueOf(x.getRequestHeaders().getFirst("Cookie"));
            List<String> sent = List.of(cookies.split(";\\s*"));
            if (!sent.contains(SsoCookie.NAME + "=" + LOGIN) || !List.of(SsoCookie.NAME + "=" + LOGIN, "JSESSIONID=cart-session")
                    .containsAll(sent)) {
                answer(x, 403, "{\"error\":\"no access\"}");
                return;
            }
            if (x.getRequestMethod().equals("POST") && (!cookies.contains("JSESSIONID=cart-session")
                    || !"cart-token".equals(x.getRequestHeaders().getFirst("X-XSRF-TOKEN")))) {
                answer(x, 403, "{\"error\":\"forbidden\"}");
                return;
            }
            String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (!body.isEmpty()) bodies.add(body);
            switch (route) {
                case "GET /api/csrf" -> {
                    x.getResponseHeaders().add("Set-Cookie", "JSESSIONID=cart-session; Path=/; HttpOnly");
                    answer(x, 200, "{\"headerName\":\"X-XSRF-TOKEN\",\"token\":\"cart-token\"}");
                }
                case "GET /api/cart" -> answer(x, 200, "{\"categories\":" + lists[0] + ",\"items\":[]}");
                case "POST /api/categories" -> {
                    lists[0] = "[{\"id\":7,\"name\":\"Care\"}]";
                    answer(x, 200, "{\"categories\":" + lists[0] + ",\"items\":[]}");
                }
                case "POST /api/items" -> answer(x, 200, "{\"categories\":" + lists[0] + ",\"items\":[]}");
                default -> answer(x, 404, "{}");
            }
        });
        cart.start();
        try {
            Path portFile = Files.writeString(dir.resolve("cart.port"), cart.getAddress().getPort() + "\n");
            CartClient client = new CartClient("http://127.0.0.1:1", "Care", portFile.toString());
            client.add(LOGIN, "Hand cream", "Pharmacy");
            assertThat(calls).containsExactly("GET /api/csrf", "GET /api/cart", "POST /api/categories", "POST /api/items");
            assertThat(bodies).hasSize(2);
            assertThat(bodies.get(0)).contains("\"name\":\"Care\"");
            assertThat(bodies.get(1)).contains("\"title\":\"Hand cream\"", "\"categoryId\":7", "\"note\":\"Pharmacy\"");
            assertThat(client.shopping(LOGIN).open()).isEmpty();

            // Another login Cart does not accept is refused, so the checks above are real.
            assertThatThrownBy(() -> client.add("c29tZW9uZS1lbHNl", "Hand cream", "Pharmacy")).hasMessageContaining("403");
            assertThatThrownBy(() -> client.shopping("c29tZW9uZS1lbHNl")).hasMessageContaining("403");
            // No login, or a value that would smuggle in other cookies, never reaches Cart.
            int before = calls.size();
            assertThatThrownBy(() -> client.shopping(null)).hasMessageContaining("No login");
            assertThatThrownBy(() -> client.add(LOGIN + "; JSESSIONID=x", "Hand cream", null)).hasMessageContaining("No login");
            assertThat(calls).hasSize(before);
        } finally {
            cart.stop(0);
        }
    }

    private static void answer(HttpExchange x, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().add("Content-Type", "application/json");
        x.sendResponseHeaders(status, bytes.length);
        x.getResponseBody().write(bytes);
        x.close();
    }
}

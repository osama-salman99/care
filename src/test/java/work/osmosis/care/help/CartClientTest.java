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
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CartClientTest {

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
            CartClient cart = new CartClient("http://127.0.0.1:1", "Care", portFile.toString(), "test-key", "owner");
            assertThat(cart.shopping().open()).containsExactly("argan hair oil");
        } finally {
            serving.stop(0);
        }
    }

    /**
     * Cart's wall lets a v1 cookie on the owner's name straight in with every privilege, without asking
     * the sign-in service; any other cookie gets nothing. This fake Cart judges Care's cookie with the same check
     * (SsoCookie.verify) and wants Cart's CSRF token and session on the changes, so Care's calls are the
     * ones the privilege wall still lets through.
     */
    @Test
    void addsAsTheOwnerWhomCartsWallLetsThrough(@TempDir Path dir) throws Exception {
        String key = "cart-client-test-key";
        List<String> calls = new CopyOnWriteArrayList<>();
        List<String> bodies = new CopyOnWriteArrayList<>();
        HttpServer cart = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String[] lists = {"[]"};
        cart.createContext("/", x -> {
            String route = x.getRequestMethod() + " " + x.getRequestURI().getPath();
            calls.add(route);
            String cookies = String.valueOf(x.getRequestHeaders().getFirst("Cookie"));
            if (!owner(key, cookies)) {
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
            CartClient client = new CartClient("http://127.0.0.1:1", "Care", portFile.toString(), key, "owner");
            client.add("Hand cream", "Pharmacy");
            assertThat(calls).containsExactly("GET /api/csrf", "GET /api/cart", "POST /api/categories", "POST /api/items");
            assertThat(bodies).hasSize(2);
            assertThat(bodies.get(0)).contains("\"name\":\"Care\"");
            assertThat(bodies.get(1)).contains("\"title\":\"Hand cream\"", "\"categoryId\":7", "\"note\":\"Pharmacy\"");
            assertThat(client.shopping().open()).isEmpty();

            // The same calls with a key Cart does not share are refused, so the checks above are real.
            CartClient stranger = new CartClient("http://127.0.0.1:1", "Care", portFile.toString(), "another-key", "owner");
            assertThatThrownBy(() -> stranger.add("Hand cream", "Pharmacy")).hasMessageContaining("403");
            assertThatThrownBy(stranger::shopping).hasMessageContaining("403");
        } finally {
            cart.stop(0);
        }
    }

    private static boolean owner(String key, String cookies) {
        for (String c : cookies.split(";\\s*")) {
            if (c.startsWith(SsoCookie.NAME + "=")) {
                Optional<SsoCookie.Identity> who = SsoCookie.verify(key, "owner",
                        c.substring(SsoCookie.NAME.length() + 1), System.currentTimeMillis() / 1000);
                return who.map(SsoCookie.Identity::owner).orElse(false);
            }
        }
        return false;
    }

    private static void answer(HttpExchange x, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().add("Content-Type", "application/json");
        x.sendResponseHeaders(status, bytes.length);
        x.getResponseBody().write(bytes);
        x.close();
    }
}

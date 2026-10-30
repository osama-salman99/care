package work.osmosis.care.help;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
            CartClient cart = new CartClient("http://127.0.0.1:1", "Care", portFile.toString(), "test-key");
            assertThat(cart.shopping().open()).containsExactly("argan hair oil");
        } finally {
            serving.stop(0);
        }
    }
}

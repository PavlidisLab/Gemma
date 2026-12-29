package ubic.gemma.core.util;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.type;

/**
 * A proxy in front of Gemma REST answers with HTML; the status code and URL must survive that.
 */
class GemmaRestApiClientNonJsonReplyTest {

    private HttpServer server;
    private GemmaRestApiClient client;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create( new InetSocketAddress( InetAddress.getLoopbackAddress(), 0 ), 0 );
        server.createContext( "/rest/v2/unavailable", exchange -> {
            byte[] body = "<html>\n<title>Service Unavailable</title>\n</html>".getBytes( StandardCharsets.UTF_8 );
            exchange.getResponseHeaders().add( "Content-Type", "text/html" );
            exchange.sendResponseHeaders( 503, body.length );
            try ( OutputStream os = exchange.getResponseBody() ) {
                os.write( body );
            }
        } );
        server.createContext( "/rest/v2/login", exchange -> {
            byte[] body = "<html>Log in</html>".getBytes( StandardCharsets.UTF_8 );
            exchange.getResponseHeaders().add( "Content-Type", "text/html" );
            exchange.sendResponseHeaders( 200, body.length );
            try ( OutputStream os = exchange.getResponseBody() ) {
                os.write( body );
            }
        } );
        server.start();
        client = new GemmaRestApiClientImpl( "http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort() );
    }

    @AfterEach
    void tearDown() {
        server.stop( 0 );
    }

    @Test
    void testHtmlErrorReply() throws IOException {
        assertThat( client.perform( "/unavailable" ) )
                .asInstanceOf( type( GemmaRestApiClient.ErrorResponse.class ) )
                .satisfies( r -> {
                    assertThat( r.getError().getCode() ).isEqualTo( 503 );
                    assertThat( r.getError().getMessage() )
                            .contains( "GET " + client.getHostUrl() + "/rest/v2/unavailable" )
                            .contains( "text/html" )
                            .contains( "Service Unavailable" );
                } );
    }

    @Test
    void testHtmlSuccessReply() {
        assertThatThrownBy( () -> client.perform( "/login" ) )
                .isInstanceOf( IOException.class )
                .hasMessageContaining( "200" )
                .hasMessageContaining( "/rest/v2/login" );
    }
}

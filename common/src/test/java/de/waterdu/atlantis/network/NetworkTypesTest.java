package de.waterdu.atlantis.network;

import com.google.testing.compile.Compilation;
import com.google.testing.compile.JavaFileObjects;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.google.testing.compile.Compiler.javac;

/**
 * Tests what the compiler accepts for {@link Network#onRequest} and {@link Network#onRequestAsync}: only a handler that
 * gives the reply type of its request.
 */
class NetworkTypesTest {

    /**
     * Checks that handlers with the right reply type compile.
     *
     * @param call the call
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "Network.onRequest(Balance.class, (player, request) -> 5L);",
        "Network.onRequest(Names.class, (player, request) -> List.of(request.prefix()));",
        "Network.onRequest(Names.class, (player, request) -> new ArrayList<String>());",
        "Network.onRequestAsync(Balance.class, (player, request) -> CompletableFuture.completedFuture(5L));",
        "Network.onRequestAsync(Names.class, (player, request) -> CompletableFuture.supplyAsync(() -> new ArrayList<String>()));",
        "Network.onRequestAsync(Balance.class, (player, request) -> CompletableFuture.failedFuture(new AddonRequestException(\"no\")));"
    })
    void aHandlerWithTheReplyTypeCompiles(String call) {
        assertThat(NetworkTypesTest.compile(call)).succeeded();
    }

    /**
     * Checks that handlers with another reply type, and handlers that give a stage to the method for a reply at once or the
     * other way around, do not compile.
     *
     * @param call the call
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "Network.onRequest(Balance.class, (player, request) -> 5);",
        "Network.onRequest(Balance.class, (player, request) -> \"x\");",
        "Network.onRequest(Balance.class, (player, request) -> CompletableFuture.completedFuture(5L));",
        "Network.onRequest(Names.class, (player, request) -> List.of(1));",
        "Network.onRequestAsync(Balance.class, (player, request) -> 5L);",
        "Network.onRequestAsync(Balance.class, (player, request) -> CompletableFuture.completedFuture(5));"
    })
    void aHandlerWithAnotherReplyTypeDoesNotCompile(String call) {
        var compilation = NetworkTypesTest.compile(call);

        assertThat(compilation).failed();
        assertThat(compilation).hadErrorContaining("incompatible");
    }

    /**
     * Compiles an addon class with a call, without the annotation processors.
     *
     * @param call the call
     * @return the compilation
     */
    private static Compilation compile(String call) {
        return javac().withProcessors().compile(JavaFileObjects.forSourceString("a.Main", """
            package a;

            import de.waterdu.atlantis.network.AddonRequest;
            import de.waterdu.atlantis.network.AddonRequestException;
            import de.waterdu.atlantis.network.Network;

            import java.util.ArrayList;
            import java.util.List;
            import java.util.UUID;
            import java.util.concurrent.CompletableFuture;

            class Main {
                record Balance(UUID account) implements AddonRequest<Long> {}

                record Names(String prefix) implements AddonRequest<List<String>> {}

                static void setup() {
                    %s
                }
            }
            """.formatted(call)));
    }
}

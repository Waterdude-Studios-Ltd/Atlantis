package de.waterdu.atlantis.mojang;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that {@link UUIDsQuery} sends each valid name once and reads bulk responses.
 */
class UUIDsQueryTest {

    /**
     * Checks that names that are not valid and names that differ only in case are left out.
     */
    @Test
    void eachValidNameIsSentOnce() {
        var query = UUIDsQuery.from(List.of("Notch", "notch", "jeb_", "bad name", "", "abcdefghijklmnopq"));

        assertThat(query.names()).containsExactlyInAnyOrder("Notch", "jeb_");
    }

    /**
     * Checks that a query without valid names completes with an empty map and sends nothing.
     */
    @Test
    void aQueryWithoutValidNamesIsEmpty() {
        var query = UUIDsQuery.from(List.of("bad name"));
        query.run();

        assertThat(query.result()).isEmpty();
    }

    /**
     * Checks that a bulk response gives a map that ignores case.
     */
    @Test
    void aBulkResponseIgnoresCase() {
        var uuids = UUIDsQuery.parse(JsonParser.parseString("""
                [{"id":"853c80ef3c3749fdaa49938b674adae6","name":"jeb_"},
                 {"id":"069a79f444e94726a5befca90e38aaf5","name":"Notch"},
                 {"errorMessage":"x"}]"""));

        assertThat(uuids).hasSize(2);
        assertThat(uuids.get("NOTCH")).isEqualTo(UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5"));
        assertThat(uuids.get("Jeb_")).isEqualTo(UUID.fromString("853c80ef-3c37-49fd-aa49-938b674adae6"));
        assertThat(UUIDsQuery.parse(null)).isEmpty();
    }
}

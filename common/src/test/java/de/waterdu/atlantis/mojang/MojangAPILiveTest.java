package de.waterdu.atlantis.mojang;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Sends each query to the real Mojang API. Needs a network connection.
 */
@Tag("integration")
class MojangAPILiveTest {

    private static final UUID NOTCH = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
    private static final UUID JEB = UUID.fromString("853c80ef-3c37-49fd-aa49-938b674adae6");
    private static final String MISSING_NAME = "zz_no_such_name";

    /**
     * Checks that a name gives its UUID in any case, and that a missing or invalid name gives {@code null}.
     */
    @Test
    void uuidQuery() throws Exception {
        assertThat(UUIDQuery.from("notch").query().get(30, TimeUnit.SECONDS)).isEqualTo(MojangAPILiveTest.NOTCH);
        assertThat(UUIDQuery.from(MojangAPILiveTest.MISSING_NAME).query().get(30, TimeUnit.SECONDS)).isNull();
        assertThat(UUIDQuery.from("bad name").query().get(30, TimeUnit.SECONDS)).isNull();
    }

    /**
     * Checks that many names give their UUIDs over more than one request, and that missing names are left out.
     */
    @Test
    void uuidsQuery() throws Exception {
        var names = List.of("Notch", "jeb_", MojangAPILiveTest.MISSING_NAME, "a1", "a2", "a3", "a4", "a5", "a6", "a7", "a8");
        var uuids = UUIDsQuery.from(names).query().get(30, TimeUnit.SECONDS);

        assertThat(uuids.get("notch")).isEqualTo(MojangAPILiveTest.NOTCH);
        assertThat(uuids.get("JEB_")).isEqualTo(MojangAPILiveTest.JEB);
        assertThat(uuids).doesNotContainKey(MojangAPILiveTest.MISSING_NAME);
    }

    /**
     * Checks that a UUID gives its name, and that a missing UUID gives an empty string.
     */
    @Test
    void usernameQuery() throws Exception {
        assertThat(UsernameQuery.from(MojangAPILiveTest.NOTCH).query().get(30, TimeUnit.SECONDS)).isEqualTo("Notch");
        assertThat(UsernameQuery.from(new UUID(0, 1)).query().get(30, TimeUnit.SECONDS)).isEmpty();
    }

    /**
     * Checks that a UUID gives a signed skin that was not rebuilt, and that a missing UUID gives an empty skin.
     */
    @Test
    void skinQuery() throws Exception {
        var skin = SkinQuery.from(MojangAPILiveTest.NOTCH).query().get(30, TimeUnit.SECONDS);

        assertThat(skin.hasSkin()).isTrue();
        assertThat(skin.hasSignature()).isTrue();
        assertThat(skin.isRebuilt()).isFalse();
        assertThat(skin.skinUrl()).startsWith("http://textures.minecraft.net/texture/");
        assertThat(SkinQuery.from(new UUID(0, 1)).query().get(30, TimeUnit.SECONDS).hasSkin()).isFalse();
    }

    /**
     * Checks that a UUID gives the name and the signed skin with one request, and that a missing UUID gives
     * {@code null}.
     */
    @Test
    void profileQuery() throws Exception {
        var profile = ProfileQuery.from(MojangAPILiveTest.JEB).query().get(30, TimeUnit.SECONDS);

        assertThat(profile).isNotNull();
        assertThat(profile.name()).isEqualTo("jeb_");
        assertThat(profile.skin().hasSignature()).isTrue();
        assertThat(profile.skin().capeUrl()).startsWith("http://textures.minecraft.net/texture/");
        assertThat(ProfileQuery.from(new UUID(0, 1)).query().get(30, TimeUnit.SECONDS)).isNull();
    }
}

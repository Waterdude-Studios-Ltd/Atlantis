package de.waterdu.atlantis.file.storage;

import com.google.gson.TypeAdapter;
import com.google.gson.annotations.JsonAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import de.waterdu.atlantis.file.database.DatabaseEncoders.Defaults;
import de.waterdu.atlantis.file.database.DatabaseSerializable;
import de.waterdu.atlantis.file.datatypes.Data;
import de.waterdu.atlantis.file.datatypes.NamedData;
import de.waterdu.atlantis.file.datatypes.PlayerData;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Data classes with database columns for the Database and Redis tests.
 */
final class DatabaseFixtures {

    /**
     * Blocks instantiation, because this class only holds fixtures.
     */
    private DatabaseFixtures() {}

    /**
     * One column per kind of encoder. Database storage requires the uuid and name fields.
     */
    public static class Record implements NamedData {

        @DatabaseSerializable(type = Defaults.VARCHAR_UUID, encoder = Defaults.UUID, primaryKey = true)
        private UUID uuid = UUID.randomUUID();

        @DatabaseSerializable(type = Defaults.VARCHAR_USERNAME, encoder = Defaults.STRING, uniqueKey = true)
        private String name = "";

        @DatabaseSerializable(type = Defaults.INT, encoder = Defaults.INT)
        public int level;

        @DatabaseSerializable(type = Defaults.DOUBLE, encoder = Defaults.DOUBLE)
        public double score;

        @DatabaseSerializable(type = Defaults.BOOLEAN, encoder = Defaults.BOOLEAN)
        public boolean flag;

        @DatabaseSerializable(type = Defaults.TEXT, encoder = Defaults.TEXT)
        public String note = "";

        @DatabaseSerializable(type = Defaults.BLOB, encoder = Defaults.BLOB)
        public String payload = "";

        @DatabaseSerializable
        public List<String> tags = new ArrayList<>();

        /**
         * Creates a record with a random UUID and an empty name.
         */
        public Record() {}

        /**
         * Creates a record with a random UUID and the given name.
         *
         * @param name the name of the record
         */
        public Record(String name) {
            this.name = name;
        }

        /**
         * @return the UUID of the record
         */
        @Override
        public UUID uuid() {
            return this.uuid;
        }

        /**
         * Sets the UUID of the record.
         *
         * @param uuid the new UUID
         */
        @Override
        public void setUUID(UUID uuid) {
            this.uuid = uuid;
        }

        /**
         * @return the UUID of the record as a string
         */
        @Override
        public String identifier() {
            return this.uuid.toString();
        }

        /**
         * @return the name of the record
         */
        @Override
        public String name() {
            return this.name;
        }

        /**
         * Sets the name of the record.
         *
         * @param name the new name
         */
        @Override
        public void setName(String name) {
            this.name = name;
        }

        /**
         * Gets a hash code from the UUID.
         *
         * @return the hash code of the UUID
         */
        @Override
        public int hashCode() {
            return this.defaultHashCode();
        }

        /**
         * Compares by UUID.
         *
         * @param obj the object to compare
         * @return {@code true} if the object is this instance, or an instance of this class with the same UUID
         */
        @Override
        public boolean equals(Object obj) {
            return this.defaultEquals(obj);
        }

        /**
         * Gets a string with the class name and the UUID.
         *
         * @return the simple class name followed by the UUID in parentheses
         */
        @Override
        public String toString() {
            return this.defaultToString();
        }
    }

    /**
     * Inherits the columns of {@link Record}, including its private uuid and name fields, and adds columns whose names
     * are SQL keywords.
     */
    public static class KeywordRecord extends Record {

        @DatabaseSerializable(type = Defaults.INT, encoder = Defaults.INT)
        public int order;

        @DatabaseSerializable(type = Defaults.VARCHAR_USERNAME, encoder = Defaults.STRING)
        public String key = "";

        @DatabaseSerializable(type = Defaults.INT, encoder = Defaults.INT)
        public int rank;

        /**
         * Creates a record with a random UUID and an empty name.
         */
        public KeywordRecord() {}
    }

    /**
     * Adds columns that can hold SQL {@code NULL} to {@link Record}.
     */
    public static class NullableRecord extends Record {

        @DatabaseSerializable(type = Defaults.INT, encoder = Defaults.INT, notNull = false)
        public Integer boxed = 5;

        @DatabaseSerializable(type = Defaults.INT, encoder = Defaults.INT, notNull = false)
        public int primitive = 7;

        @DatabaseSerializable(type = Defaults.TEXT, encoder = Defaults.TEXT, notNull = false)
        public String text = "text";

        /**
         * Creates a record with a random UUID and an empty name.
         */
        public NullableRecord() {}
    }

    /**
     * Adds a column whose stored value fails to decode with an {@link Error}.
     */
    public static class BrokenRecord extends Record {

        @DatabaseSerializable
        public BrokenValue broken = new BrokenValue();

        /**
         * Creates a record with a random UUID and an empty name.
         */
        public BrokenRecord() {}
    }

    /**
     * Player data with the columns of {@link Record}, whose name has a unique key.
     */
    public static class PlayerRecord extends Record implements PlayerData {

        /**
         * Creates a record with a random UUID and an empty name.
         */
        public PlayerRecord() {}

        /**
         * Creates a record with a random UUID and the given name.
         *
         * @param name the name of the player
         */
        public PlayerRecord(String name) {
            super(name);
        }

        /**
         * @return the name of the player
         */
        @Override
        public String name() {
            return super.name();
        }

        /**
         * Does nothing.
         *
         * @param player the player that logs in
         */
        @Override
        public void onLogin(ServerPlayer player) {}

        /**
         * Does nothing.
         *
         * @param player the player that logs out
         */
        @Override
        public void onLogout(ServerPlayer player) {}
    }

    /**
     * Player data whose name declares no unique key.
     */
    public static class PlainNamePlayerRecord extends ShrunkRecord implements PlayerData {

        /**
         * Creates a record with a random UUID and an empty name.
         */
        public PlainNamePlayerRecord() {}

        /**
         * @return the name of the player
         */
        @Override
        public String name() {
            return super.name();
        }

        /**
         * Does nothing.
         *
         * @param player the player that logs in
         */
        @Override
        public void onLogin(ServerPlayer player) {}

        /**
         * Does nothing.
         *
         * @param player the player that logs out
         */
        @Override
        public void onLogout(ServerPlayer player) {}
    }

    /**
     * Player data whose name has the default column type of the annotation, JSON.
     */
    public static class JsonNamePlayerRecord implements PlayerData {

        @DatabaseSerializable(type = Defaults.VARCHAR_UUID, encoder = Defaults.UUID, primaryKey = true)
        private UUID uuid = UUID.randomUUID();

        @DatabaseSerializable
        private String name = "";

        /**
         * Creates a record with a random UUID and an empty name.
         */
        public JsonNamePlayerRecord() {}

        /**
         * @return the UUID of the player
         */
        @Override
        public UUID uuid() {
            return this.uuid;
        }

        /**
         * Sets the UUID of the player.
         *
         * @param uuid the new UUID
         */
        @Override
        public void setUUID(UUID uuid) {
            this.uuid = uuid;
        }

        /**
         * @return the UUID of the player as a string
         */
        @Override
        public String identifier() {
            return this.uuid.toString();
        }

        /**
         * @return the name of the player
         */
        @Override
        public String name() {
            return this.name;
        }

        /**
         * Sets the name of the player.
         *
         * @param name the new name
         */
        @Override
        public void setName(String name) {
            this.name = name;
        }

        /**
         * Does nothing.
         *
         * @param player the player that logs in
         */
        @Override
        public void onLogin(ServerPlayer player) {}

        /**
         * Does nothing.
         *
         * @param player the player that logs out
         */
        @Override
        public void onLogout(ServerPlayer player) {}
    }

    /**
     * A value that writes as text, and throws an error when it reads.
     */
    @JsonAdapter(BrokenValue.Adapter.class)
    public static class BrokenValue {

        /**
         * The adapter of the value.
         */
        public static class Adapter extends TypeAdapter<BrokenValue> {

            /**
             * Writes a fixed text.
             *
             * @param out the writer
             * @param value the value, which is ignored
             * @throws IOException if the writer fails
             */
            @Override
            public void write(JsonWriter out, BrokenValue value) throws IOException {
                out.value("value");
            }

            /**
             * Fails as code that needs a class that is gone.
             *
             * @param in the reader, which is not used
             * @return nothing
             */
            @Override
            public BrokenValue read(JsonReader in) {
                throw new NoClassDefFoundError("a/removed/Type");
            }
        }
    }

    /**
     * A later version of {@link Record} with new fields of each kind, with default values that are not {@code null}.
     */
    public static class GrownRecord extends Record {

        @DatabaseSerializable(type = Defaults.INT, encoder = Defaults.INT)
        public Integer bonus = 3;

        @DatabaseSerializable
        public List<String> homes = new ArrayList<>(List.of("spawn"));

        @DatabaseSerializable(type = Defaults.TEXT, encoder = Defaults.TEXT, notNull = false)
        public String title = "it's \\ new";

        @DatabaseSerializable(notNull = false)
        public List<String> perks = new ArrayList<>(List.of("perk"));

        /**
         * Creates a record with a random UUID and an empty name.
         */
        public GrownRecord() {}
    }

    /**
     * A later version of {@link Record}: the name is no longer unique, the level can be {@code null}, and the other
     * fields are gone.
     */
    public static class ShrunkRecord implements NamedData {

        @DatabaseSerializable(type = Defaults.VARCHAR_UUID, encoder = Defaults.UUID, primaryKey = true)
        private UUID uuid = UUID.randomUUID();

        @DatabaseSerializable(type = Defaults.VARCHAR_USERNAME, encoder = Defaults.STRING)
        private String name = "";

        @DatabaseSerializable(type = Defaults.INT, encoder = Defaults.INT, notNull = false)
        public @Nullable Integer level = null;

        /**
         * Creates a record with a random UUID and an empty name.
         */
        public ShrunkRecord() {}

        @Override
        public UUID uuid() {
            return this.uuid;
        }

        @Override
        public void setUUID(UUID uuid) {
            this.uuid = uuid;
        }

        @Override
        public String identifier() {
            return this.uuid.toString();
        }

        @Override
        public String name() {
            return this.name;
        }

        @Override
        public void setName(String name) {
            this.name = name;
        }
    }

    /**
     * Adds a column with a type that MySQL does not know, so that the table cannot be created.
     */
    public static class BadTypeRecord extends Record {

        @DatabaseSerializable(type = "NOT_A_TYPE", encoder = Defaults.STRING)
        public String bad = "";

        /**
         * Creates a record with a random UUID and an empty name.
         */
        public BadTypeRecord() {}
    }

    /**
     * A schema whose primary key is generated by the database.
     */
    public static class AutoIncrementRecord implements Data {

        @DatabaseSerializable(type = Defaults.INT, encoder = Defaults.INT, primaryKey = true, autoIncrement = true)
        public int id;

        @DatabaseSerializable(type = Defaults.VARCHAR_UUID, encoder = Defaults.UUID, uniqueKey = true)
        private UUID uuid = UUID.randomUUID();

        @DatabaseSerializable(type = Defaults.VARCHAR_USERNAME, encoder = Defaults.STRING)
        private String name = "";

        /**
         * @return the UUID of the record
         */
        @Override
        public UUID uuid() {
            return this.uuid;
        }

        /**
         * Sets the UUID of the record.
         *
         * @param uuid the new UUID
         */
        @Override
        public void setUUID(UUID uuid) {
            this.uuid = uuid;
        }

        /**
         * @return the UUID of the record as a string
         */
        @Override
        public String identifier() {
            return this.uuid.toString();
        }

        /**
         * Gets a hash code from the UUID.
         *
         * @return the hash code of the UUID
         */
        @Override
        public int hashCode() {
            return this.defaultHashCode();
        }

        /**
         * Compares by UUID.
         *
         * @param obj the object to compare
         * @return {@code true} if the object is this instance, or an instance of this class with the same UUID
         */
        @Override
        public boolean equals(Object obj) {
            return this.defaultEquals(obj);
        }

        /**
         * Gets a string with the class name and the UUID.
         *
         * @return the simple class name followed by the UUID in parentheses
         */
        @Override
        public String toString() {
            return this.defaultToString();
        }
    }

    /**
     * Data replicated over Redis.
     */
    public static class RedisRecord implements Data {

        private UUID uuid = UUID.randomUUID();
        public int value;

        /**
         * @return the UUID of the record
         */
        @Override
        public UUID uuid() {
            return this.uuid;
        }

        /**
         * Sets the UUID of the record.
         *
         * @param uuid the new UUID
         */
        @Override
        public void setUUID(UUID uuid) {
            this.uuid = uuid;
        }

        /**
         * @return the UUID of the record as a string
         */
        @Override
        public String identifier() {
            return this.uuid.toString();
        }

        /**
         * Gets a hash code from the UUID.
         *
         * @return the hash code of the UUID
         */
        @Override
        public int hashCode() {
            return this.defaultHashCode();
        }

        /**
         * Compares by UUID.
         *
         * @param obj the object to compare
         * @return {@code true} if the object is this instance, or an instance of this class with the same UUID
         */
        @Override
        public boolean equals(Object obj) {
            return this.defaultEquals(obj);
        }

        /**
         * Gets a string with the class name and the UUID.
         *
         * @return the simple class name followed by the UUID in parentheses
         */
        @Override
        public String toString() {
            return this.defaultToString();
        }
    }

    /**
     * The same data under a second config. It represents another server on the same Redis channel.
     */
    public static class RedisReplica extends RedisRecord {}

    /**
     * Holds the same data as {@link RedisRecord} for a third server on the same channel.
     */
    public static class RedisLateJoiner extends RedisRecord {}
}

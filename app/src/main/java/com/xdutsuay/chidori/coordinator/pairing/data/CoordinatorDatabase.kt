package com.xdutsuay.chidori.coordinator.pairing.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.xdutsuay.chidori.coordinator.model.PairingState
import com.xdutsuay.chidori.coordinator.pairing.PairingSecretKeys
import com.xdutsuay.chidori.secrets.SecretStore

/**
 * Deliberately separate from `data/AppDatabase` (a different .db file) so
 * `net/coordinator` has zero schema/compile coupling to `inference/`'s
 * persistence, per `CHIDORI_PROTOCOL.md` §3.4.
 *
 * Version 2 moved the bearer auth token out of the plaintext `authToken`
 * column into a Keystore-backed [SecretStore] (plan S7); see [MIGRATION_1_2].
 * Version 3 added nullable per-desktop connection metadata
 * (`lastSeen` / `lastConnected` / `lastProtocolVersion` / `lastUsedAt`) for the
 * multi-desktop work (M2); see [migration2To3].
 * Version 4 added the phone-only durable remote chat cache (`remote_chat_messages`)
 * for F1; see [MIGRATION_3_4]. No wire-contract or token-storage change.
 * Schemas are exported to `app/schemas/` so migrations stay reviewable.
 */
@Database(
    entities = [PairedInstanceEntity::class, RemoteChatMessageEntity::class],
    version = 4,
    exportSchema = true,
)
abstract class CoordinatorDatabase : RoomDatabase() {

    abstract fun pairedInstanceDao(): PairedInstanceDao

    abstract fun remoteChatDao(): RemoteChatDao

    companion object {
        @Volatile
        private var INSTANCE: CoordinatorDatabase? = null

        fun getInstance(context: Context, secretStore: SecretStore): CoordinatorDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    CoordinatorDatabase::class.java,
                    "chidori_coordinator.db",
                )
                    .addMigrations(migration1To2(secretStore), migration2To3(), MIGRATION_3_4)
                    .build()
                    .also { INSTANCE = it }
            }
        }

        /**
         * v1 → v2: move every non-blank plaintext `authToken` into
         * [secretStore] under the same key the runtime uses
         * ([PairingSecretKeys]), then recreate `paired_instances` without the
         * plaintext column.
         *
         * If the secret store cannot be written (e.g. Keystore entry
         * invalidated), the row is kept with `REQUIRES_REPAIR` instead of
         * failing the migration or crashing: the user re-pairs, nothing else
         * is lost. Migration is idempotent on retry because Room reruns it from
         * the v1 database when the transaction rolls back.
         */
        fun migration1To2(secretStore: SecretStore): Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val legacyTokens = mutableListOf<Pair<String, String>>()
                db.query(
                    "SELECT instanceId, authToken FROM paired_instances " +
                        "WHERE authToken IS NOT NULL AND authToken != ''"
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        legacyTokens += cursor.getString(0) to cursor.getString(1)
                    }
                }

                val unrecoverable = mutableSetOf<String>()
                legacyTokens.forEach { (instanceId, token) ->
                    val stored = runCatching {
                        secretStore.put(PairingSecretKeys.authToken(instanceId), token)
                    }
                    if (stored.isFailure) unrecoverable += instanceId
                }

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `paired_instances_new` (" +
                        "`instanceId` TEXT NOT NULL, " +
                        "`displayName` TEXT NOT NULL, " +
                        "`lastKnownHost` TEXT NOT NULL, " +
                        "`lastKnownPort` INTEGER NOT NULL, " +
                        "`pairingState` TEXT NOT NULL, " +
                        "`nodeModeEnabled` INTEGER NOT NULL, " +
                        "`pairedAtEpochMillis` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`instanceId`))"
                )
                db.execSQL(
                    "INSERT INTO `paired_instances_new` " +
                        "(`instanceId`, `displayName`, `lastKnownHost`, `lastKnownPort`, " +
                        "`pairingState`, `nodeModeEnabled`, `pairedAtEpochMillis`) " +
                        "SELECT `instanceId`, `displayName`, `lastKnownHost`, `lastKnownPort`, " +
                        "`pairingState`, `nodeModeEnabled`, `pairedAtEpochMillis` " +
                        "FROM `paired_instances`"
                )
                db.execSQL("DROP TABLE `paired_instances`")
                db.execSQL("ALTER TABLE `paired_instances_new` RENAME TO `paired_instances`")

                unrecoverable.forEach { instanceId ->
                    db.execSQL(
                        "UPDATE `paired_instances` SET `pairingState` = ? WHERE `instanceId` = ?",
                        arrayOf(PairingState.REQUIRES_REPAIR.name, instanceId),
                    )
                }
            }
        }

        /**
         * v2 → v3: add the per-desktop connection metadata as nullable
         * columns (M2). Plain ALTER TABLE: no row rewrite, so pairing state,
         * endpoint and the token in [SecretStore] are untouched; existing
         * rows read as null and the active-desktop resolver falls back to
         * `pairedAtEpochMillis DESC` (exactly the old `paired.first()`).
         */
        fun migration2To3(): Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `paired_instances` ADD COLUMN `lastSeenAtEpochMillis` INTEGER")
                db.execSQL("ALTER TABLE `paired_instances` ADD COLUMN `lastConnectedAtEpochMillis` INTEGER")
                db.execSQL("ALTER TABLE `paired_instances` ADD COLUMN `lastProtocolVersion` TEXT")
                db.execSQL("ALTER TABLE `paired_instances` ADD COLUMN `lastUsedAtEpochMillis` INTEGER")
            }
        }

        /**
         * v3 → v4 (F1): create the phone-only remote chat cache and its
         * `(instanceId, sessionId, sentAtEpochMillis, messageId)` ordering
         * index. Additive only — paired rows, tokens and existing migrations
         * are untouched; no foreign-key cascade that would break legacy rows.
         */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `remote_chat_messages` (" +
                        "`instanceId` TEXT NOT NULL, " +
                        "`sessionId` TEXT NOT NULL, " +
                        "`messageId` TEXT NOT NULL, " +
                        "`fromUser` INTEGER NOT NULL, " +
                        "`text` TEXT NOT NULL, " +
                        "`sentAtEpochMillis` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`instanceId`, `sessionId`, `messageId`))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_remote_chat_messages_order` " +
                        "ON `remote_chat_messages` " +
                        "(`instanceId`, `sessionId`, `sentAtEpochMillis`, `messageId`)"
                )
            }
        }

        fun migration3To4(): Migration = MIGRATION_3_4
    }
}

package me.tayebyassine.homestead.database;

import com.j256.ormlite.jdbc.JdbcConnectionSource;
import com.j256.ormlite.jdbc.db.SqliteDatabaseType;
import com.j256.ormlite.misc.TransactionManager;
import com.j256.ormlite.support.ConnectionSource;
import com.j256.ormlite.support.DatabaseConnection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A connection that the server closed while it was idle (a restart, a timeout) must not fail the
 * next operation: the source opens a new one.
 */
class DatabaseReconnectTest {

    @TempDir
    Path folder;

    private String url() {
        return "jdbc:sqlite:" + folder.resolve("test.db");
    }

    /**
     * Use a connection, give it back, then close it under the source, as a server does.
     */
    private static void dropIdleConnection(ConnectionSource source) throws Exception {
        DatabaseConnection connection = source.getReadWriteConnection(null);
        assertEquals(1L, connection.queryForLong("SELECT 1"));
        source.releaseConnection(connection);

        connection.getUnderlyingConnection().close();
    }

    private static long inTransaction(ConnectionSource source) throws SQLException {
        return TransactionManager.callInTransaction(source,
                () -> source.getReadWriteConnection(null).queryForLong("SELECT 1"));
    }

    @Test
    void theNextTransactionGetsANewConnection() throws Exception {
        try (ConnectionSource source = Database.pooledConnectionSource(url(), null, null, new SqliteDatabaseType())) {
            dropIdleConnection(source);

            assertEquals(1L, inTransaction(source));
            // And it stays usable.
            assertEquals(1L, inTransaction(source));
        }
    }

    @Test
    void aConnectionClosedWhileInUseIsNotHandedOutAgain() throws Exception {
        try (ConnectionSource source = Database.pooledConnectionSource(url(), null, null, new SqliteDatabaseType())) {
            DatabaseConnection connection = source.getReadWriteConnection(null);
            connection.getUnderlyingConnection().close();
            source.releaseConnection(connection);

            assertEquals(1L, inTransaction(source));
        }
    }

    @Test
    void aSingleCachedConnectionNeverRecovers() throws Exception {
        // What the plugin used before: every later operation fails.
        try (ConnectionSource source = new JdbcConnectionSource(url(), new SqliteDatabaseType())) {
            dropIdleConnection(source);

            SQLException first = assertThrows(SQLException.class, () -> inTransaction(source));
            assertEquals("Connection has already been closed", first.getMessage());
            assertThrows(SQLException.class, () -> inTransaction(source));
        }
    }
}

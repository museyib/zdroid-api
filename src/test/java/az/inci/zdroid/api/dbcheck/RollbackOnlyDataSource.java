package az.inci.zdroid.api.dbcheck;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * Hands out connections that can never make a change permanent: auto-commit is off and cannot be
 * turned back on, {@code commit()} rolls back instead, and closing a connection rolls it back
 * first. Lets the whole application run against a real ERP database (some reads, like
 * SP_GET_USER_TERM_PARAMS, insert rows) while leaving the database exactly as it was.
 */
final class RollbackOnlyDataSource extends DelegatingDataSource {

    private final AtomicInteger blockedCommits = new AtomicInteger();

    RollbackOnlyDataSource(DataSource target) {
        super(target);
    }

    /** How many times the application asked to commit; each was turned into a rollback. */
    int blockedCommits() {
        return blockedCommits.get();
    }

    @Override
    public Connection getConnection() throws SQLException {
        return wrap(super.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return wrap(super.getConnection(username, password));
    }

    private Connection wrap(Connection target) throws SQLException {
        target.setAutoCommit(false);
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "commit" -> {
                        blockedCommits.incrementAndGet();
                        target.rollback();
                        yield null;
                    }
                    case "setAutoCommit" -> null;   // stays off: turning it on would commit
                    case "getAutoCommit" -> false;
                    case "close" -> {
                        try {
                            if (!target.isClosed()) {
                                target.rollback();
                            }
                        } finally {
                            target.close();
                        }
                        yield null;
                    }
                    case "unwrap" -> {   // never hand out the raw connection, which could commit
                        if (((Class<?>) args[0]).isInstance(proxy)) {
                            yield proxy;
                        }
                        throw new SQLException("unwrap is not allowed on a rollback-only connection");
                    }
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "RollbackOnly[" + target + "]";
                    default -> {
                        try {
                            yield method.invoke(target, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    }
                });
    }
}

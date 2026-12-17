import com.intra.sqlconsole.platform.db.ConnectionPool;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.util.Properties;
import java.util.logging.Logger;

/** 不连数据库验证连接池借还不会泄漏 permit（修复“数据库连接池繁忙”回归测试）。 */
public final class PoolTest {

    public static void main(String[] args) throws Exception {
        DriverManager.registerDriver(new FakeDriver());
        ConnectionPool pool = new ConnectionPool("test", "jdbc:fake:test", "u", "p", 2, 1000, 1000);

        Connection a = pool.borrow();
        Connection b = pool.borrow();
        pool.release(a);
        pool.release(b);

        long start = System.currentTimeMillis();
        Connection c = pool.borrow();
        Connection d = pool.borrow();
        long elapsed = System.currentTimeMillis() - start;
        if (elapsed > 1000) {
            throw new IllegalStateException("归还后再次借出耗时过长，疑似 permit 未释放: " + elapsed + "ms");
        }
        pool.release(c);
        pool.release(d);

        for (int i = 0; i < 20; i++) {
            Connection x = pool.borrow();
            pool.release(x);
        }
        pool.close();
        System.out.println("[PASS] 连接池连续借还 24 次正常，复用耗时 " + elapsed + "ms");
    }

    /** 最小 JDBC 驱动，只实现连接池借用/归还需要的 Connection 方法。 */
    private static final class FakeDriver implements Driver {
        @Override
        public Connection connect(String url, Properties info) throws SQLException {
            if (!acceptsURL(url)) {
                return null;
            }
            final boolean[] closed = {false};
            InvocationHandler handler = new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    String name = method.getName();
                    if ("isClosed".equals(name)) return closed[0];
                    if ("isValid".equals(name)) return !closed[0];
                    if ("close".equals(name)) { closed[0] = true; return null; }
                    if ("setAutoCommit".equals(name) || "clearWarnings".equals(name)) return null;
                    if ("toString".equals(name)) return "FakeConnection";
                    if ("hashCode".equals(name)) return System.identityHashCode(proxy);
                    if ("equals".equals(name)) return proxy == args[0];
                    Class<?> type = method.getReturnType();
                    if (type == boolean.class) return false;
                    if (type == int.class) return 0;
                    if (type == long.class) return 0L;
                    if (type == short.class) return (short) 0;
                    if (type == byte.class) return (byte) 0;
                    if (type == float.class) return 0f;
                    if (type == double.class) return 0d;
                    if (type == char.class) return '\0';
                    return null;
                }
            };
            return (Connection) Proxy.newProxyInstance(FakeDriver.class.getClassLoader(),
                    new Class<?>[]{Connection.class}, handler);
        }

        @Override public boolean acceptsURL(String url) { return url != null && url.startsWith("jdbc:fake:"); }
        @Override public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) { return new DriverPropertyInfo[0]; }
        @Override public int getMajorVersion() { return 1; }
        @Override public int getMinorVersion() { return 0; }
        @Override public boolean jdbcCompliant() { return false; }
        @Override public Logger getParentLogger() { return Logger.getLogger("fake"); }
    }
}

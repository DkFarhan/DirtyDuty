package com.dirtyduty.app.support;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * Records the SQL of every statement the test's own thread runs through the application's data
 * source (from {@link #reset} on), so a scheduled job never gets counted.
 */
public final class StatementCounter implements BeanPostProcessor {
  private static final List<String> STATEMENTS = new CopyOnWriteArrayList<>();
  private static volatile Thread counted;
  private static volatile int held;
  private static volatile int mostHeld;

  @Override
  public Object postProcessAfterInitialization(Object bean, String name) {
    return bean instanceof DataSource source && !(bean instanceof Counting)
        ? new Counting(source)
        : bean;
  }

  public static void reset() {
    counted = Thread.currentThread();
    STATEMENTS.clear();
    held = 0;
    mostHeld = 0;
  }

  /** The most connections the counted thread had open at the same moment. */
  public static int mostConnectionsHeld() {
    return mostHeld;
  }

  public static List<String> statements() {
    return List.copyOf(STATEMENTS);
  }

  /** The recorded statements that change data (SELECT ... FOR UPDATE only locks). */
  public static List<String> writes() {
    return STATEMENTS.stream()
        .filter(sql -> !sql.strip().toUpperCase(Locale.ROOT).startsWith("SELECT"))
        .toList();
  }

  private static final class Counting extends DelegatingDataSource {
    Counting(DataSource target) {
      super(target);
    }

    @Override
    public Connection getConnection() throws SQLException {
      Connection target = super.getConnection();
      boolean own = Thread.currentThread() == counted;
      if (own) {
        held++;
        mostHeld = Math.max(mostHeld, held);
      }
      AtomicBoolean open = new AtomicBoolean(own);
      return proxy(
          Connection.class,
          target,
          (method, args, result) -> {
            if (method.getName().equals("close") && open.compareAndSet(true, false)) {
              held--;
            }
            if (result instanceof PreparedStatement statement) {
              return counting(PreparedStatement.class, statement, (String) args[0]);
            }
            return result instanceof Statement statement
                ? counting(Statement.class, statement, null)
                : result;
          });
    }

    private static <T extends Statement> T counting(Class<T> type, T target, String sql) {
      return proxy(
          type,
          target,
          (method, args, result) -> {
            if (Thread.currentThread() == counted && method.getName().startsWith("execute")) {
              STATEMENTS.add(sql != null ? sql : String.valueOf(args == null ? "" : args[0]));
            }
            return result;
          });
    }

    private interface After {
      Object apply(Method method, Object[] args, Object result);
    }

    private static <T> T proxy(Class<T> type, T target, After after) {
      InvocationHandler handler =
          (self, method, args) -> {
            try {
              return after.apply(method, args, method.invoke(target, args));
            } catch (InvocationTargetException exception) {
              throw exception.getCause();
            }
          };
      return type.cast(
          Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
  }
}

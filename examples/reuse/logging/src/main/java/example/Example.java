package example;

import com.titanexchange.logging.*;
import java.util.concurrent.*;

public class Example {
  public static void main(String[] args) throws Exception {
    var parent = TraceContext.root();
    try (var scope = MdcScope.open(parent); var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      executor.submit(TracedTask.child(() -> {
        var child = MdcScope.current();
        if (!child.rootUuid().equals(parent.rootUuid()) || child.uuid().equals(parent.uuid()))
          throw new AssertionError("child trace");
      })).get(2, TimeUnit.SECONDS);
    }
    if (MdcScope.current() != null) throw new AssertionError("trace leaked");
    System.out.println("PASS: child UUID, timeout, result propagation, scope cleanup");
  }
}

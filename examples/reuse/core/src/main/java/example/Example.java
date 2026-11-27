package example;

import com.titanexchange.common.*;
import java.util.List;

public class Example {
  public static void main(String[] args) {
    var page = PageSlice.of(List.of("first", "second", "extra"), 2);
    if (page.items().size() != 2 || !page.hasNext()) throw new AssertionError("page");
    if (RetryDelay.seconds(3, 1, 10) != 4) throw new AssertionError("retry");
    System.out.println("PASS: core only, no Spring/DB/Kafka");
  }
}

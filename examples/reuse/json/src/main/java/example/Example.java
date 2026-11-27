package example;

import com.titanexchange.common.JsonSupport;
import java.math.BigDecimal;

public class Example {
  public record Item(String name, BigDecimal price) {}
  public static void main(String[] args) {
    var item = new Item("book", new BigDecimal("123.4500"));
    var json = JsonSupport.mapper().writeValueAsString(item);
    if (!item.equals(JsonSupport.mapper().readValue(json, Item.class))) throw new AssertionError("JSON");
    System.out.println("PASS: JSON round trip");
  }
}

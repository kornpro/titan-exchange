package example;

import com.titanexchange.logging.Slf4jMDCFilterConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.boot.web.servlet.FilterRegistrationBean;

public class Example {
  public static void main(String[] args) {
    // 실제 웹 앱에서는 이 설정을 @Import합니다. 여기서는 독립 Bean 생성을 확인합니다.
    try (var context = new AnnotationConfigApplicationContext(Slf4jMDCFilterConfiguration.class)) {
      if (context.getBean(FilterRegistrationBean.class).getFilter() == null) throw new AssertionError("filter");
    }
    System.out.println("PASS: opt-in servlet tracing configuration");
  }
}

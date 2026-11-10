package com.titanexchange.admin;

import static org.assertj.core.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class CapacityPlannerTest {
  private final JsonMapper json = JsonMapper.builder().build();

  private CapacityPlanner.Input input(String key, long value) throws Exception {
    var node =
        (tools.jackson.databind.node.ObjectNode)
            json.readTree(Files.readString(Path.of("dev/scale/assumptions.json")));
    node.put(key, value);
    return json.treeToValue(node, CapacityPlanner.Input.class);
  }

  @Test
  void unknownMeasurementNeverBecomesCapacityApproval() throws Exception {
    var report = CapacityPlanner.calculate(input("apps", 2));
    assertThat(report.status()).isEqualTo("UNMEASURED");
    assertThat(report.checks().getFirst().demand()).isEqualTo("24");
    assertThat(report.checks().get(4).demand()).isEqualTo("1448.393 GiB");
    assertThat(report.checks().get(5).demand()).isEqualTo("90");
  }

  @Test
  void standbyDoesNotMultiplyFinancialWriteCapacity() throws Exception {
    var report = CapacityPlanner.calculate(input("measuredCommandsPerSecond", 100));
    assertThat(report.checks().get(2).limit()).isEqualTo("70");
    assertThat(report.checks().get(2).status()).isEqualTo("EXCEEDED");
    assertThat(report.checks().get(3).demand()).isEqualTo("14286 ms");
    assertThat(CapacityPlanner.calculate(input("apps", 10)).checks().getFirst().status())
        .isEqualTo("EXCEEDED");
  }

  @Test
  void backlogNeedsSpareThroughputAndRetentionMargin() throws Exception {
    assertThat(
            CapacityPlanner.calculate(input("eventDrainPerSecond", 100))
                .checks()
                .getLast()
                .status())
        .isEqualTo("EXCEEDED");
    assertThat(
            CapacityPlanner.calculate(input("eventRetentionSeconds", 90))
                .checks()
                .getLast()
                .status())
        .isEqualTo("EXCEEDED");
    assertThat(CapacityPlanner.calculate(input("storageBudgetGiB", 100)).checks().get(4).status())
        .isEqualTo("EXCEEDED");
  }

  @Test
  void invalidOrMissingBudgetsAreRejected() throws Exception {
    var invalid = input("apps", 0);
    assertThatThrownBy(() -> CapacityPlanner.calculate(invalid))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> CapacityPlanner.calculate(null))
        .isInstanceOf(IllegalArgumentException.class);
  }
}

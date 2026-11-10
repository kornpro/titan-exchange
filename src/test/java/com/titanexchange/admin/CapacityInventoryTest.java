package com.titanexchange.admin;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;

class CapacityInventoryTest {
  @Test
  void databaseTimeoutIsNotReportedAsAnEmptyHealthyDatabase() {
    var mapper = mock(CapacityMapper.class);
    when(mapper.tables()).thenThrow(new QueryTimeoutException("test"));
    var inventory = new CapacityInventory(mapper);
    assertThat(inventory.read().status()).isEqualTo("UNAVAILABLE");
    assertThat(inventory.read().status()).isEqualTo("UNAVAILABLE");
    verify(mapper, times(1)).tables();
    verify(mapper, never()).partitions();
  }

  @Test
  void repeatedOperatorsShareOneObservation() {
    var mapper = mock(CapacityMapper.class);
    when(mapper.tables()).thenReturn(List.of());
    when(mapper.partitions()).thenReturn(List.of());
    var inventory = new CapacityInventory(mapper);
    var first = inventory.read();
    assertThat(inventory.read()).isSameAs(first);
    verify(mapper, times(1)).tables();
    verify(mapper, times(1)).partitions();
  }
}

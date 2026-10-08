package com.titanexchange.market;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class MarketQueryServiceTest {
  private final MarketMapper mapper = mock(MarketMapper.class);
  private final MarketQueryService service = new MarketQueryService(mapper);

  private MarketSummary market(String symbol) {
    return new MarketSummary(symbol, "BTC", "USD", "OPEN");
  }

  @Test
  void readsOneExtraAndUsesLastReturnedRowAsCursor() {
    when(mapper.findPage(null, 3)).thenReturn(List.of(market("A"), market("B"), market("C")));
    MarketPage page = service.findPage(null, 2);
    assertThat(page.items()).extracting(MarketSummary::symbol).containsExactly("A", "B");
    assertThat(page.nextCursor()).isEqualTo("B");
    assertThat(page.hasNext()).isTrue();
  }

  @Test
  void finalPageHasNoCursor() {
    when(mapper.findPage("B", 3)).thenReturn(List.of(market("C")));
    assertThat(service.findPage("B", 2).nextCursor()).isNull();
    when(mapper.findPage("C", 3)).thenReturn(List.of());
    assertThat(service.findPage("C", 2).items()).isEmpty();
  }

  @Test
  void rejectsInvalidInputBeforeDatabaseAccess() {
    assertThatIllegalArgumentException().isThrownBy(() -> service.findPage(null, 201));
    assertThatIllegalArgumentException().isThrownBy(() -> service.findPage(null, 0));
    assertThatIllegalArgumentException().isThrownBy(() -> service.findPage(" ", 50));
    verifyNoInteractions(mapper);
  }
}

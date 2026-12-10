package org.fitznet.fitznetapi.service.fridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.fitznet.fitznetapi.dto.requests.FridgeItemRequestDto;
import org.fitznet.fitznetapi.dto.responses.FridgeItemDto;
import org.fitznet.fitznetapi.dto.responses.FridgeListDto;
import org.fitznet.fitznetapi.model.FridgeItem;
import org.fitznet.fitznetapi.repository.FridgeItemRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class FridgeServiceTest {

  @Mock private FridgeItemRepository items;
  @InjectMocks private FridgeService service;

  @Test
  void shouldListSoonestExpiryFirstCappedAtTheMaximum() {
    FridgeItem milk =
        FridgeItem.builder().id("1").ownerUsername("alice").name("Milk").expiresOn("2026-12-10").build();
    when(items.findByOwnerUsername(any(), any())).thenReturn(List.of(milk));
    when(items.countByOwnerUsername("alice")).thenReturn(1L);

    FridgeListDto list = service.list("alice");

    assertEquals(1, list.total());
    assertEquals("Milk", list.items().get(0).name());
    ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
    verify(items).findByOwnerUsername(org.mockito.ArgumentMatchers.eq("alice"), page.capture());
    assertEquals(FridgeService.MAX_ITEMS, page.getValue().getPageSize());
    assertEquals(Sort.Direction.ASC, page.getValue().getSort().getOrderFor("expiresOn").getDirection());
  }

  @Test
  void shouldTrimTheNameDropABlankQuantityAndStampBothDates() {
    when(items.countByOwnerUsername("alice")).thenReturn(0L);
    when(items.save(any())).thenAnswer(inv -> inv.getArgument(0));

    FridgeItemDto created = service.create("alice", new FridgeItemRequestDto("  Eggs ", "  ", "2026-12-31"));

    assertEquals("Eggs", created.name());
    assertNull(created.quantity());
    assertEquals("2026-12-31", created.expiresOn());
    assertEquals(created.createdAt(), created.updatedAt());
  }

  @Test
  void shouldRejectDatesThatDoNotExist() {
    ResponseStatusException ex =
        assertThrows(
            ResponseStatusException.class,
            () -> service.create("alice", new FridgeItemRequestDto("Eggs", null, "2026-02-30")));
    assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    verify(items, never()).save(any());
  }

  @Test
  void shouldRejectANewItemWhenTheFridgeIsFull() {
    when(items.countByOwnerUsername("alice")).thenReturn((long) FridgeService.MAX_ITEMS);
    ResponseStatusException ex =
        assertThrows(
            ResponseStatusException.class,
            () -> service.create("alice", new FridgeItemRequestDto("Eggs", null, "2026-12-31")));
    assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    verify(items, never()).save(any());
  }

  @Test
  void shouldKeepTheDateAddedOnUpdate() {
    Instant added = Instant.parse("2026-12-01T10:00:00Z");
    FridgeItem item =
        FridgeItem.builder()
            .id("1")
            .ownerUsername("alice")
            .name("Milk")
            .expiresOn("2026-12-10")
            .createdAt(added)
            .updatedAt(added)
            .build();
    when(items.findByIdAndOwnerUsername("1", "alice")).thenReturn(Optional.of(item));
    when(items.save(any())).thenAnswer(inv -> inv.getArgument(0));

    FridgeItemDto updated = service.update("alice", "1", new FridgeItemRequestDto("Oat milk", "1 L", "2026-12-20"));

    assertEquals("Oat milk", updated.name());
    assertEquals("1 L", updated.quantity());
    assertEquals("2026-12-20", updated.expiresOn());
    assertEquals(added, updated.createdAt());
    assertTrue(updated.updatedAt().isAfter(added));
  }

  @Test
  void shouldTreatSomeoneElsesItemAsMissing() {
    when(items.findByIdAndOwnerUsername("1", "bob")).thenReturn(Optional.empty());
    ResponseStatusException ex =
        assertThrows(ResponseStatusException.class, () -> service.delete("bob", "1"));
    assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
    verify(items, never()).delete(any());
  }
}

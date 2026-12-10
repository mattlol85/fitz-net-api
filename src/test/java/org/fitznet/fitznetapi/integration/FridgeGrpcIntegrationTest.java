package org.fitznet.fitznetapi.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import java.util.concurrent.atomic.AtomicReference;
import org.fitznet.fitznetapi.config.EmbeddedMongoTestConfiguration;
import org.fitznet.fitznetapi.grpc.proto.CreateFridgeItemRequest;
import org.fitznet.fitznetapi.grpc.proto.DeleteFridgeItemRequest;
import org.fitznet.fitznetapi.grpc.proto.DeleteFridgeItemResponse;
import org.fitznet.fitznetapi.grpc.proto.FridgeItem;
import org.fitznet.fitznetapi.grpc.proto.FridgeItemInput;
import org.fitznet.fitznetapi.grpc.proto.FridgeServiceGrpc;
import org.fitznet.fitznetapi.grpc.proto.ListFridgeItemsRequest;
import org.fitznet.fitznetapi.grpc.proto.ListFridgeItemsResponse;
import org.fitznet.fitznetapi.grpc.proto.UpdateFridgeItemRequest;
import org.fitznet.fitznetapi.repository.FridgeItemRepository;
import org.fitznet.fitznetapi.repository.UserRepository;
import org.fitznet.fitznetapi.support.TestUsers;
import org.fitznet.fitznetapi.util.JwtUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/** The fridge RPCs over a real socket. */
@SpringBootTest
@Import(EmbeddedMongoTestConfiguration.class)
class FridgeGrpcIntegrationTest {

  private static final Metadata.Key<String> AUTHORIZATION =
      Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);
  private static final Metadata.Key<String> HTTP_STATUS =
      Metadata.Key.of("x-http-status", Metadata.ASCII_STRING_MARSHALLER);
  private static final Metadata.Key<String> CORRELATION_ID =
      Metadata.Key.of("x-correlation-id", Metadata.ASCII_STRING_MARSHALLER);

  @LocalGrpcServerPort private int port;
  @Autowired private UserRepository userRepository;
  @Autowired private FridgeItemRepository fridge;
  @Autowired private JwtUtil jwtUtil;

  private ManagedChannel channel;
  private String alice;
  private String bob;
  private String plain;

  @BeforeEach
  void setUp() {
    channel = ManagedChannelBuilder.forAddress("localhost", port).usePlaintext().build();
    clean();
    alice = TestUsers.saveUser(userRepository, jwtUtil, "alice", "USER", "LORINET_ACCESS");
    bob = TestUsers.saveUser(userRepository, jwtUtil, "bob", "USER", "LORINET_ACCESS");
    plain = TestUsers.saveUser(userRepository, jwtUtil, "plain", "USER");
  }

  @AfterEach
  void tearDown() {
    channel.shutdownNow();
    clean();
  }

  private void clean() {
    userRepository.deleteAll();
    fridge.deleteAll();
  }

  private FridgeServiceGrpc.FridgeServiceBlockingStub fridgeAs(String token) {
    Metadata headers = new Metadata();
    headers.put(AUTHORIZATION, "Bearer " + token);
    return FridgeServiceGrpc.newBlockingStub(channel)
        .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
  }

  private static void assertStatus(Status.Code code, String httpStatus, Executable call) {
    StatusRuntimeException ex = assertThrows(StatusRuntimeException.class, call);
    assertEquals(code, ex.getStatus().getCode(), ex.getStatus().toString());
    assertEquals(httpStatus, ex.getTrailers().get(HTTP_STATUS));
  }

  private static FridgeItemInput input(String name, String expiresOn) {
    return FridgeItemInput.newBuilder().setName(name).setExpiresOn(expiresOn).build();
  }

  private static CreateFridgeItemRequest create(String name, String expiresOn) {
    return CreateFridgeItemRequest.newBuilder().setItem(input(name, expiresOn)).build();
  }

  @Test
  void shouldCreateListUpdateAndDeleteFridgeItems() {
    FridgeItem butter = fridgeAs(alice).createFridgeItem(create("Butter", "2026-12-20"));
    FridgeItem milk =
        fridgeAs(alice)
            .createFridgeItem(
                CreateFridgeItemRequest.newBuilder()
                    .setItem(input("Milk", "2026-12-10").toBuilder().setQuantity("1 carton"))
                    .build());
    assertEquals("1 carton", milk.getQuantity());
    assertFalse(butter.hasQuantity());
    assertTrue(milk.hasCreatedAt());

    ListFridgeItemsResponse list =
        fridgeAs(alice).listFridgeItems(ListFridgeItemsRequest.getDefaultInstance());
    assertEquals(2, list.getTotal());
    assertEquals("Milk", list.getItems(0).getName());
    assertEquals("Butter", list.getItems(1).getName());

    FridgeItem updated =
        fridgeAs(alice)
            .updateFridgeItem(
                UpdateFridgeItemRequest.newBuilder()
                    .setItemId(milk.getId())
                    .setItem(input("Oat milk", "2026-12-30"))
                    .build());
    assertEquals("Oat milk", updated.getName());
    assertEquals("2026-12-30", updated.getExpiresOn());
    assertEquals(milk.getCreatedAt(), updated.getCreatedAt());

    DeleteFridgeItemResponse deleted =
        fridgeAs(alice)
            .deleteFridgeItem(DeleteFridgeItemRequest.newBuilder().setItemId(butter.getId()).build());
    assertTrue(deleted.getDeleted());
    assertEquals(1, fridgeAs(alice).listFridgeItems(ListFridgeItemsRequest.getDefaultInstance()).getTotal());
  }

  @Test
  void shouldRejectCallsWithoutAccessOrWithInvalidInput() {
    assertStatus(
        Status.Code.UNAUTHENTICATED,
        "401",
        () ->
            FridgeServiceGrpc.newBlockingStub(channel)
                .listFridgeItems(ListFridgeItemsRequest.getDefaultInstance()));
    assertStatus(
        Status.Code.PERMISSION_DENIED,
        "403",
        () -> fridgeAs(plain).listFridgeItems(ListFridgeItemsRequest.getDefaultInstance()));
    assertStatus(
        Status.Code.INVALID_ARGUMENT,
        "400",
        () -> fridgeAs(alice).createFridgeItem(CreateFridgeItemRequest.getDefaultInstance()));
    assertStatus(
        Status.Code.INVALID_ARGUMENT,
        "400",
        () -> fridgeAs(alice).createFridgeItem(create("Milk", "2026-02-30")));
    assertStatus(
        Status.Code.INVALID_ARGUMENT,
        "400",
        () -> fridgeAs(alice).deleteFridgeItem(DeleteFridgeItemRequest.getDefaultInstance()));
  }

  @Test
  void shouldHideOtherUsersItems() {
    FridgeItem milk = fridgeAs(alice).createFridgeItem(create("Milk", "2026-12-10"));
    assertEquals(0, fridgeAs(bob).listFridgeItems(ListFridgeItemsRequest.getDefaultInstance()).getTotal());
    assertStatus(
        Status.Code.NOT_FOUND,
        "404",
        () ->
            fridgeAs(bob)
                .deleteFridgeItem(DeleteFridgeItemRequest.newBuilder().setItemId(milk.getId()).build()));
  }

  @Test
  void shouldEchoTheCorrelationId() {
    Metadata sent = new Metadata();
    sent.put(AUTHORIZATION, "Bearer " + alice);
    sent.put(CORRELATION_ID, "grpc-fridge-1");
    AtomicReference<Metadata> received = new AtomicReference<>();
    FridgeServiceGrpc.newBlockingStub(channel)
        .withInterceptors(
            MetadataUtils.newAttachHeadersInterceptor(sent),
            MetadataUtils.newCaptureMetadataInterceptor(received, new AtomicReference<>()))
        .listFridgeItems(ListFridgeItemsRequest.getDefaultInstance());
    assertEquals("grpc-fridge-1", received.get().get(CORRELATION_ID));
  }
}

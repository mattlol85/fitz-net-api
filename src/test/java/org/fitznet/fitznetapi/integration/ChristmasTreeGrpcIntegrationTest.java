package org.fitznet.fitznetapi.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.protobuf.Struct;
import com.google.protobuf.Value;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import java.time.Instant;
import java.util.List;
import org.fitznet.fitznetapi.config.EmbeddedMongoTestConfiguration;
import org.fitznet.fitznetapi.grpc.proto.ChristmasTree;
import org.fitznet.fitznetapi.grpc.proto.ChristmasTreeServiceGrpc;
import org.fitznet.fitznetapi.grpc.proto.ChristmasTreeStatus;
import org.fitznet.fitznetapi.grpc.proto.GetChristmasTreeRequest;
import org.fitznet.fitznetapi.grpc.proto.GetChristmasTreeStateRequest;
import org.fitznet.fitznetapi.grpc.proto.GetChristmasTreeStatusRequest;
import org.fitznet.fitznetapi.grpc.proto.ListHubspaceDevicesRequest;
import org.fitznet.fitznetapi.grpc.proto.LoginToHubspaceRequest;
import org.fitznet.fitznetapi.grpc.proto.SelectChristmasTreeDeviceRequest;
import org.fitznet.fitznetapi.grpc.proto.SetChristmasTreeStateRequest;
import org.fitznet.fitznetapi.grpc.proto.SubmitHubspaceCodeRequest;
import org.fitznet.fitznetapi.grpc.proto.TreeStateInput;
import org.fitznet.fitznetapi.grpc.proto.TreeStateList;
import org.fitznet.fitznetapi.grpc.proto.UnlinkHubspaceRequest;
import org.fitznet.fitznetapi.repository.ChristmasTreeLinkRepository;
import org.fitznet.fitznetapi.repository.UserRepository;
import org.fitznet.fitznetapi.service.christmastree.HubspaceClient;
import org.fitznet.fitznetapi.support.TestUsers;
import org.fitznet.fitznetapi.util.JwtUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The Christmas tree RPCs over a real socket, with HubSpace itself mocked. */
@SpringBootTest
@Import(EmbeddedMongoTestConfiguration.class)
class ChristmasTreeGrpcIntegrationTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Metadata.Key<String> AUTHORIZATION =
      Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);
  private static final Metadata.Key<String> HTTP_STATUS =
      Metadata.Key.of("x-http-status", Metadata.ASCII_STRING_MARSHALLER);

  @LocalGrpcServerPort private int port;
  @Autowired private UserRepository userRepository;
  @Autowired private ChristmasTreeLinkRepository links;
  @Autowired private JwtUtil jwtUtil;
  @MockitoBean private HubspaceClient hubspace;

  private ManagedChannel channel;
  private String admin;
  private String elf;
  private String plain;

  @BeforeEach
  void setUp() {
    channel = ManagedChannelBuilder.forAddress("localhost", port).usePlaintext().build();
    clean();
    admin = TestUsers.saveUser(userRepository, jwtUtil, "admin", "USER", "ADMIN");
    elf = TestUsers.saveUser(userRepository, jwtUtil, "elf", "USER", "CHRISTMAS_TREE");
    plain = TestUsers.saveUser(userRepository, jwtUtil, "plain", "USER");
  }

  @AfterEach
  void tearDown() {
    channel.shutdownNow();
    clean();
  }

  private void clean() {
    userRepository.deleteAll();
    links.deleteAll();
  }

  private ChristmasTreeServiceGrpc.ChristmasTreeServiceBlockingStub as(String token) {
    Metadata headers = new Metadata();
    headers.put(AUTHORIZATION, "Bearer " + token);
    return ChristmasTreeServiceGrpc.newBlockingStub(channel)
        .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
  }

  private static void assertStatus(Status.Code code, String httpStatus, Executable call) {
    StatusRuntimeException ex = assertThrows(StatusRuntimeException.class, call);
    assertEquals(code, ex.getStatus().getCode(), ex.getStatus().toString());
    assertEquals(httpStatus, ex.getTrailers().get(HTTP_STATUS));
  }

  @Test
  @SuppressWarnings("unchecked")
  void shouldLinkWithAnEmailedCodeChooseAndControlTheTree() {
    HubspaceClient.PendingLogin pending = mock(HubspaceClient.PendingLogin.class);
    when(hubspace.login("me@example.com", "pw")).thenReturn(new HubspaceClient.LoginResult(null, pending));
    when(hubspace.submitCode(pending, "123456"))
        .thenReturn(new HubspaceClient.Tokens("bearer-1", "refresh-1", Instant.now().plusSeconds(300)));
    when(hubspace.accountId("bearer-1")).thenReturn("acct-1");
    when(hubspace.metadevices("bearer-1", "acct-1"))
        .thenReturn(MAPPER.readTree(ChristmasTreeIntegrationTest.DEVICES));

    ChristmasTreeStatus waiting =
        as(admin)
            .loginToHubspace(
                LoginToHubspaceRequest.newBuilder().setEmail("me@example.com").setPassword("pw").build());
    assertTrue(waiting.getCodePending());
    ChristmasTreeStatus linked =
        as(admin).submitHubspaceCode(SubmitHubspaceCodeRequest.newBuilder().setCode("123456").build());
    assertTrue(linked.getLinked());
    assertEquals("me@example.com", linked.getHubspaceUsername());

    assertEquals(
        "abc123",
        as(admin).listHubspaceDevices(ListHubspaceDevicesRequest.getDefaultInstance()).getDevices(0).getDeviceId());
    as(admin).selectChristmasTreeDevice(SelectChristmasTreeDeviceRequest.newBuilder().setDeviceId("tree-1").build());

    ChristmasTreeStatus status = as(elf).getChristmasTreeStatus(GetChristmasTreeStatusRequest.getDefaultInstance());
    assertEquals("tree-1", status.getDeviceId());
    assertFalse(status.hasHubspaceUsername());
    assertFalse(status.getCanManage());

    ChristmasTree tree = as(elf).getChristmasTree(GetChristmasTreeRequest.getDefaultInstance());
    assertEquals("Living Room Tree", tree.getDevice().getName());
    assertEquals("brightness", tree.getFunctions(0).getFieldsOrThrow("functionClass").getStringValue());
    assertEquals(80, tree.getStates(0).getValue().getNumberValue());

    when(hubspace.putState(eq("bearer-1"), eq("acct-1"), eq("tree-1"), anyList()))
        .thenAnswer(i -> MAPPER.valueToTree(i.getArgument(3)));
    Value red =
        Value.newBuilder()
            .setStructValue(
                Struct.newBuilder()
                    .putFields(
                        "color-rgb",
                        Value.newBuilder()
                            .setStructValue(Struct.newBuilder().putFields("r", number(255)).putFields("g", number(0)))
                            .build()))
            .build();
    TreeStateList echoed =
        as(elf)
            .setChristmasTreeState(
                SetChristmasTreeStateRequest.newBuilder()
                    .addValues(TreeStateInput.newBuilder().setFunctionClass("color-rgb").setValue(red))
                    .addValues(
                        TreeStateInput.newBuilder()
                            .setFunctionClass("brightness")
                            .setValue(number(40)))
                    .build());
    assertEquals(2, echoed.getStatesCount());
    ArgumentCaptor<List<JsonNode>> sent = ArgumentCaptor.forClass(List.class);
    verify(hubspace).putState(eq("bearer-1"), eq("acct-1"), eq("tree-1"), sent.capture());
    // Whole numbers reach HubSpace as integers, not 40.0.
    assertTrue(sent.getValue().get(1).get("value").isIntegralNumber());
    assertEquals(255, sent.getValue().get(0).get("value").get("color-rgb").get("r").asInt());

    when(hubspace.state("bearer-1", "acct-1", "tree-1"))
        .thenReturn(MAPPER.readTree("[{\"functionClass\":\"power\",\"value\":\"on\"}]"));
    assertEquals(
        "on",
        as(elf).getChristmasTreeState(GetChristmasTreeStateRequest.getDefaultInstance())
            .getStates(0).getValue().getStringValue());

    assertFalse(as(admin).unlinkHubspace(UnlinkHubspaceRequest.getDefaultInstance()).getLinked());
  }

  @Test
  void shouldRejectCallsWithoutPermissionOrWithInvalidInput() {
    assertStatus(
        Status.Code.PERMISSION_DENIED,
        "403",
        () -> as(plain).getChristmasTreeStatus(GetChristmasTreeStatusRequest.getDefaultInstance()));
    assertStatus(
        Status.Code.PERMISSION_DENIED,
        "403",
        () -> as(elf).listHubspaceDevices(ListHubspaceDevicesRequest.getDefaultInstance()));
    assertStatus(
        Status.Code.UNAUTHENTICATED,
        "401",
        () ->
            ChristmasTreeServiceGrpc.newBlockingStub(channel)
                .getChristmasTree(GetChristmasTreeRequest.getDefaultInstance()));
    assertStatus(
        Status.Code.INVALID_ARGUMENT,
        "400",
        () -> as(admin).loginToHubspace(LoginToHubspaceRequest.newBuilder().setEmail("me@example.com").build()));
    assertStatus(
        Status.Code.INVALID_ARGUMENT,
        "400",
        () -> as(elf).setChristmasTreeState(SetChristmasTreeStateRequest.getDefaultInstance()));
    assertStatus(
        Status.Code.FAILED_PRECONDITION,
        "412",
        () -> as(elf).getChristmasTree(GetChristmasTreeRequest.getDefaultInstance()));
  }

  private static Value number(double n) {
    return Value.newBuilder().setNumberValue(n).build();
  }
}

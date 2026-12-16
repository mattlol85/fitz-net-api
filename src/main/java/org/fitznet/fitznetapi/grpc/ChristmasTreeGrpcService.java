package org.fitznet.fitznetapi.grpc;

import static org.fitznet.fitznetapi.grpc.ProtoMapper.reply;

import io.grpc.stub.StreamObserver;
import org.fitznet.fitznetapi.controller.ChristmasTreeController;
import org.fitznet.fitznetapi.dto.requests.ChristmasTreeDeviceRequestDto;
import org.fitznet.fitznetapi.dto.requests.HubspaceCodeRequestDto;
import org.fitznet.fitznetapi.dto.requests.HubspaceLoginRequestDto;
import org.fitznet.fitznetapi.grpc.proto.ChristmasTree;
import org.fitznet.fitznetapi.grpc.proto.ChristmasTreeServiceGrpc;
import org.fitznet.fitznetapi.grpc.proto.ChristmasTreeStatus;
import org.fitznet.fitznetapi.grpc.proto.GetChristmasTreeRequest;
import org.fitznet.fitznetapi.grpc.proto.GetChristmasTreeStateRequest;
import org.fitznet.fitznetapi.grpc.proto.GetChristmasTreeStatusRequest;
import org.fitznet.fitznetapi.grpc.proto.ListHubspaceDevicesRequest;
import org.fitznet.fitznetapi.grpc.proto.ListHubspaceDevicesResponse;
import org.fitznet.fitznetapi.grpc.proto.LoginToHubspaceRequest;
import org.fitznet.fitznetapi.grpc.proto.SelectChristmasTreeDeviceRequest;
import org.fitznet.fitznetapi.grpc.proto.SetChristmasTreeStateRequest;
import org.fitznet.fitznetapi.grpc.proto.SubmitHubspaceCodeRequest;
import org.fitznet.fitznetapi.grpc.proto.TreeStateList;
import org.fitznet.fitznetapi.grpc.proto.UnlinkHubspaceRequest;
import org.springframework.grpc.server.service.GrpcService;

/**
 * gRPC equivalent of {@link ChristmasTreeController}; permissions ({@code CHRISTMAS_TREE} or
 * {@code ADMIN}, ADMIN for setup) are enforced by the controller bean.
 */
@GrpcService
public class ChristmasTreeGrpcService extends ChristmasTreeServiceGrpc.ChristmasTreeServiceImplBase {

  private final ChristmasTreeController controller;
  private final GrpcRequestValidator validator;

  public ChristmasTreeGrpcService(
      ChristmasTreeController controller, GrpcRequestValidator validator) {
    this.controller = controller;
    this.validator = validator;
  }

  @Override
  public void getChristmasTreeStatus(
      GetChristmasTreeStatusRequest request, StreamObserver<ChristmasTreeStatus> observer) {
    reply(observer, ChristmasTreeProtoMapper.toProto(controller.getChristmasTreeStatus()));
  }

  @Override
  public void loginToHubspace(
      LoginToHubspaceRequest request, StreamObserver<ChristmasTreeStatus> observer) {
    reply(
        observer,
        ChristmasTreeProtoMapper.toProto(
            controller.loginToHubspace(
                validator.valid(
                    new HubspaceLoginRequestDto(request.getEmail(), request.getPassword())))));
  }

  @Override
  public void submitHubspaceCode(
      SubmitHubspaceCodeRequest request, StreamObserver<ChristmasTreeStatus> observer) {
    reply(
        observer,
        ChristmasTreeProtoMapper.toProto(
            controller.submitHubspaceCode(
                validator.valid(new HubspaceCodeRequestDto(request.getCode())))));
  }

  @Override
  public void unlinkHubspace(
      UnlinkHubspaceRequest request, StreamObserver<ChristmasTreeStatus> observer) {
    reply(observer, ChristmasTreeProtoMapper.toProto(controller.unlinkHubspace()));
  }

  @Override
  public void listHubspaceDevices(
      ListHubspaceDevicesRequest request, StreamObserver<ListHubspaceDevicesResponse> observer) {
    reply(observer, ChristmasTreeProtoMapper.toProto(controller.listHubspaceDevices()));
  }

  @Override
  public void selectChristmasTreeDevice(
      SelectChristmasTreeDeviceRequest request, StreamObserver<ChristmasTreeStatus> observer) {
    reply(
        observer,
        ChristmasTreeProtoMapper.toProto(
            controller.selectChristmasTreeDevice(
                validator.valid(new ChristmasTreeDeviceRequestDto(request.getDeviceId())))));
  }

  @Override
  public void getChristmasTree(
      GetChristmasTreeRequest request, StreamObserver<ChristmasTree> observer) {
    reply(observer, ChristmasTreeProtoMapper.toProto(controller.getChristmasTree()));
  }

  @Override
  public void getChristmasTreeState(
      GetChristmasTreeStateRequest request, StreamObserver<TreeStateList> observer) {
    reply(observer, ChristmasTreeProtoMapper.toProto(controller.getChristmasTreeState()));
  }

  @Override
  public void setChristmasTreeState(
      SetChristmasTreeStateRequest request, StreamObserver<TreeStateList> observer) {
    reply(
        observer,
        ChristmasTreeProtoMapper.toProto(
            controller.setChristmasTreeState(
                validator.valid(ChristmasTreeProtoMapper.fromProto(request)))));
  }
}

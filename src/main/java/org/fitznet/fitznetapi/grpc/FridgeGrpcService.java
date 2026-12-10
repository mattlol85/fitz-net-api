package org.fitznet.fitznetapi.grpc;

import static org.fitznet.fitznetapi.grpc.ProtoMapper.reply;

import io.grpc.stub.StreamObserver;
import org.fitznet.fitznetapi.controller.FridgeController;
import org.fitznet.fitznetapi.grpc.proto.CreateFridgeItemRequest;
import org.fitznet.fitznetapi.grpc.proto.DeleteFridgeItemRequest;
import org.fitznet.fitznetapi.grpc.proto.DeleteFridgeItemResponse;
import org.fitznet.fitznetapi.grpc.proto.FridgeItem;
import org.fitznet.fitznetapi.grpc.proto.FridgeServiceGrpc;
import org.fitznet.fitznetapi.grpc.proto.ListFridgeItemsRequest;
import org.fitznet.fitznetapi.grpc.proto.ListFridgeItemsResponse;
import org.fitznet.fitznetapi.grpc.proto.UpdateFridgeItemRequest;
import org.springframework.grpc.server.service.GrpcService;

/**
 * gRPC equivalent of {@link FridgeController}; {@code LORINET_ACCESS}/{@code ADMIN} is enforced by
 * the controller bean.
 */
@GrpcService
public class FridgeGrpcService extends FridgeServiceGrpc.FridgeServiceImplBase {

  private final FridgeController fridgeController;
  private final GrpcRequestValidator validator;

  public FridgeGrpcService(FridgeController fridgeController, GrpcRequestValidator validator) {
    this.fridgeController = fridgeController;
    this.validator = validator;
  }

  @Override
  public void listFridgeItems(
      ListFridgeItemsRequest request, StreamObserver<ListFridgeItemsResponse> observer) {
    reply(observer, FridgeProtoMapper.toProto(fridgeController.listFridgeItems()));
  }

  @Override
  public void createFridgeItem(CreateFridgeItemRequest request, StreamObserver<FridgeItem> observer) {
    reply(
        observer,
        FridgeProtoMapper.toProto(
            fridgeController.createFridgeItem(
                validator.valid(FridgeProtoMapper.fromProto(request.hasItem(), request.getItem())))));
  }

  @Override
  public void updateFridgeItem(UpdateFridgeItemRequest request, StreamObserver<FridgeItem> observer) {
    String id = validator.required("item_id", request.getItemId());
    reply(
        observer,
        FridgeProtoMapper.toProto(
            fridgeController.updateFridgeItem(
                id,
                validator.valid(FridgeProtoMapper.fromProto(request.hasItem(), request.getItem())))));
  }

  @Override
  public void deleteFridgeItem(
      DeleteFridgeItemRequest request, StreamObserver<DeleteFridgeItemResponse> observer) {
    reply(
        observer,
        FridgeProtoMapper.toProto(
            fridgeController.deleteFridgeItem(validator.required("item_id", request.getItemId()))));
  }
}

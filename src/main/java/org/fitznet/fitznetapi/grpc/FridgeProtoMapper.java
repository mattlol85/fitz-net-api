package org.fitznet.fitznetapi.grpc;

import static org.fitznet.fitznetapi.grpc.ProtoMapper.ifPresent;
import static org.fitznet.fitznetapi.grpc.ProtoMapper.optional;

import java.util.Map;
import org.fitznet.fitznetapi.dto.requests.FridgeItemRequestDto;
import org.fitznet.fitznetapi.dto.responses.DeleteFridgeItemResponseDto;
import org.fitznet.fitznetapi.dto.responses.FridgeItemDto;
import org.fitznet.fitznetapi.dto.responses.FridgeListDto;
import org.fitznet.fitznetapi.grpc.proto.DeleteFridgeItemResponse;
import org.fitznet.fitznetapi.grpc.proto.FridgeItem;
import org.fitznet.fitznetapi.grpc.proto.FridgeItemInput;
import org.fitznet.fitznetapi.grpc.proto.ListFridgeItemsResponse;

/** Conversions between the fridge REST DTOs and their {@code fridge.proto} messages. */
final class FridgeProtoMapper {

  private FridgeProtoMapper() {}

  static FridgeItem toProto(FridgeItemDto dto) {
    FridgeItem.Builder b = FridgeItem.newBuilder();
    ifPresent(dto.id(), b::setId);
    ifPresent(dto.name(), b::setName);
    ifPresent(dto.quantity(), b::setQuantity);
    ifPresent(dto.expiresOn(), b::setExpiresOn);
    ifPresent(dto.createdAt(), at -> b.setCreatedAt(ProtoMapper.toProto(at)));
    ifPresent(dto.updatedAt(), at -> b.setUpdatedAt(ProtoMapper.toProto(at)));
    return b.build();
  }

  static ListFridgeItemsResponse toProto(FridgeListDto dto) {
    ListFridgeItemsResponse.Builder b = ListFridgeItemsResponse.newBuilder().setTotal(dto.total());
    dto.items().forEach(item -> b.addItems(toProto(item)));
    return b.build();
  }

  static DeleteFridgeItemResponse toProto(DeleteFridgeItemResponseDto dto) {
    DeleteFridgeItemResponse.Builder b = DeleteFridgeItemResponse.newBuilder().setDeleted(dto.deleted());
    ifPresent(dto.id(), b::setId);
    return b.build();
  }

  static FridgeItemRequestDto fromProto(boolean present, FridgeItemInput input) {
    if (!present) {
      throw new RequestValidationException(Map.of("item", "must not be null"));
    }
    return new FridgeItemRequestDto(
        input.getName(), optional(input.hasQuantity(), input.getQuantity()), input.getExpiresOn());
  }
}

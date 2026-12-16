package org.fitznet.fitznetapi.grpc;

import static org.fitznet.fitznetapi.grpc.ProtoMapper.ifPresent;
import static org.fitznet.fitznetapi.grpc.ProtoMapper.optional;

import com.google.protobuf.ListValue;
import com.google.protobuf.NullValue;
import com.google.protobuf.Struct;
import com.google.protobuf.Value;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fitznet.fitznetapi.dto.requests.ChristmasTreeStateRequestDto;
import org.fitznet.fitznetapi.dto.requests.TreeStateValueDto;
import org.fitznet.fitznetapi.dto.responses.ChristmasTreeDto;
import org.fitznet.fitznetapi.dto.responses.ChristmasTreeStatusDto;
import org.fitznet.fitznetapi.dto.responses.HubspaceDeviceDto;
import org.fitznet.fitznetapi.dto.responses.HubspaceDeviceListDto;
import org.fitznet.fitznetapi.dto.responses.TreeStateDto;
import org.fitznet.fitznetapi.dto.responses.TreeStateListDto;
import org.fitznet.fitznetapi.grpc.proto.ChristmasTree;
import org.fitznet.fitznetapi.grpc.proto.ChristmasTreeStatus;
import org.fitznet.fitznetapi.grpc.proto.HubspaceDevice;
import org.fitznet.fitznetapi.grpc.proto.ListHubspaceDevicesResponse;
import org.fitznet.fitznetapi.grpc.proto.SetChristmasTreeStateRequest;
import org.fitznet.fitznetapi.grpc.proto.TreeState;
import org.fitznet.fitznetapi.grpc.proto.TreeStateInput;
import org.fitznet.fitznetapi.grpc.proto.TreeStateList;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Conversions between the Christmas tree REST DTOs and {@code christmas_tree.proto}. HubSpace's
 * free-form JSON travels as {@code google.protobuf.Value}/{@code Struct}; whole numbers come back
 * as integers so HubSpace sees {@code 80}, not {@code 80.0}.
 */
final class ChristmasTreeProtoMapper {

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private ChristmasTreeProtoMapper() {}

  static ChristmasTreeStatus toProto(ChristmasTreeStatusDto dto) {
    ChristmasTreeStatus.Builder b =
        ChristmasTreeStatus.newBuilder()
            .setSuccess(dto.success())
            .setLinked(dto.linked())
            .setCodePending(dto.codePending())
            .setCanManage(dto.canManage());
    ifPresent(dto.message(), b::setMessage);
    ifPresent(dto.hubspaceUsername(), b::setHubspaceUsername);
    ifPresent(dto.deviceId(), b::setDeviceId);
    ifPresent(dto.deviceName(), b::setDeviceName);
    return b.build();
  }

  static HubspaceDevice toProto(HubspaceDeviceDto dto) {
    HubspaceDevice.Builder b = HubspaceDevice.newBuilder();
    ifPresent(dto.id(), b::setId);
    ifPresent(dto.deviceId(), b::setDeviceId);
    ifPresent(dto.name(), b::setName);
    ifPresent(dto.deviceClass(), b::setDeviceClass);
    ifPresent(dto.model(), b::setModel);
    ifPresent(dto.manufacturer(), b::setManufacturer);
    ifPresent(dto.image(), b::setImage);
    ifPresent(dto.children(), b::addAllChildren);
    return b.build();
  }

  static ListHubspaceDevicesResponse toProto(HubspaceDeviceListDto dto) {
    ListHubspaceDevicesResponse.Builder b = ListHubspaceDevicesResponse.newBuilder();
    dto.devices().forEach(d -> b.addDevices(toProto(d)));
    return b.build();
  }

  static TreeState toProto(TreeStateDto dto) {
    TreeState.Builder b = TreeState.newBuilder().setValue(toValue(dto.value()));
    ifPresent(dto.functionClass(), b::setFunctionClass);
    ifPresent(dto.functionInstance(), b::setFunctionInstance);
    ifPresent(dto.lastUpdateTime(), b::setLastUpdateTime);
    return b.build();
  }

  static TreeStateList toProto(TreeStateListDto dto) {
    TreeStateList.Builder b = TreeStateList.newBuilder();
    dto.states().forEach(s -> b.addStates(toProto(s)));
    return b.build();
  }

  static ChristmasTree toProto(ChristmasTreeDto dto) {
    ChristmasTree.Builder b = ChristmasTree.newBuilder().setDevice(toProto(dto.device()));
    for (JsonNode fn : dto.functions()) {
      Value v = toValue(fn);
      b.addFunctions(v.hasStructValue() ? v.getStructValue() : Struct.getDefaultInstance());
    }
    dto.states().forEach(s -> b.addStates(toProto(s)));
    return b.build();
  }

  static ChristmasTreeStateRequestDto fromProto(SetChristmasTreeStateRequest request) {
    List<TreeStateValueDto> values = new ArrayList<>();
    for (TreeStateInput in : request.getValuesList()) {
      values.add(
          new TreeStateValueDto(
              in.getFunctionClass(),
              optional(in.hasFunctionInstance(), in.getFunctionInstance()),
              in.hasValue() ? toJson(in.getValue()) : NODES.nullNode()));
    }
    return new ChristmasTreeStateRequestDto(values);
  }

  static Value toValue(JsonNode node) {
    if (node == null || node.isNull() || node.isMissingNode()) {
      return Value.newBuilder().setNullValue(NullValue.NULL_VALUE).build();
    }
    if (node.isBoolean()) {
      return Value.newBuilder().setBoolValue(node.asBoolean()).build();
    }
    if (node.isNumber()) {
      return Value.newBuilder().setNumberValue(node.asDouble()).build();
    }
    if (node.isArray()) {
      ListValue.Builder list = ListValue.newBuilder();
      node.forEach(item -> list.addValues(toValue(item)));
      return Value.newBuilder().setListValue(list).build();
    }
    if (node.isObject()) {
      Struct.Builder struct = Struct.newBuilder();
      for (Map.Entry<String, JsonNode> e : node.properties()) {
        struct.putFields(e.getKey(), toValue(e.getValue()));
      }
      return Value.newBuilder().setStructValue(struct).build();
    }
    return Value.newBuilder().setStringValue(node.asString("")).build();
  }

  static JsonNode toJson(Value value) {
    return switch (value.getKindCase()) {
      case BOOL_VALUE -> NODES.booleanNode(value.getBoolValue());
      case NUMBER_VALUE -> {
        double d = value.getNumberValue();
        yield d == Math.rint(d) && Math.abs(d) < 9.0e15 ? NODES.numberNode((long) d) : NODES.numberNode(d);
      }
      case STRING_VALUE -> NODES.stringNode(value.getStringValue());
      case LIST_VALUE -> {
        ArrayNode arr = NODES.arrayNode();
        value.getListValue().getValuesList().forEach(v -> arr.add(toJson(v)));
        yield arr;
      }
      case STRUCT_VALUE -> {
        ObjectNode obj = NODES.objectNode();
        value.getStructValue().getFieldsMap().forEach((k, v) -> obj.set(k, toJson(v)));
        yield obj;
      }
      default -> NODES.nullNode();
    };
  }
}

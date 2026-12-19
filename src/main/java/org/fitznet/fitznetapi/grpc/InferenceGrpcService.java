package org.fitznet.fitznetapi.grpc;

import static org.fitznet.fitznetapi.grpc.ProtoMapper.reply;
import static org.fitznet.fitznetapi.grpc.ProtoMapper.toProto;

import com.google.protobuf.Empty;
import io.grpc.stub.StreamObserver;
import org.fitznet.fitznetapi.controller.InferenceController;
import org.fitznet.fitznetapi.dto.InferenceDto;
import org.fitznet.fitznetapi.grpc.proto.InferenceDashboard;
import org.fitznet.fitznetapi.grpc.proto.InferenceDecision;
import org.fitznet.fitznetapi.grpc.proto.InferenceKey;
import org.fitznet.fitznetapi.grpc.proto.InferenceServiceGrpc;
import org.fitznet.fitznetapi.grpc.proto.InferenceValidation;
import org.fitznet.fitznetapi.grpc.proto.IssueKeyRequest;
import org.fitznet.fitznetapi.grpc.proto.IssuedKey;
import org.fitznet.fitznetapi.grpc.proto.PrivacyRequest;
import org.fitznet.fitznetapi.grpc.proto.RevokeKeyRequest;
import org.springframework.grpc.server.service.GrpcService;

@GrpcService
public class InferenceGrpcService extends InferenceServiceGrpc.InferenceServiceImplBase {
  private final InferenceController controller;
  private final GrpcRequestValidator validator;

  public InferenceGrpcService(InferenceController controller, GrpcRequestValidator validator) {
    this.controller = controller;
    this.validator = validator;
  }

  @Override
  public void dashboard(Empty request, StreamObserver<InferenceDashboard> out) {
    reply(out, map(controller.dashboard()));
  }

  @Override
  public void issueKey(IssueKeyRequest request, StreamObserver<IssuedKey> out) {
    var key = controller.issueKey(validator.valid(new InferenceDto.Issue(request.getName(),
        request.getScopesCount() == 0 ? null : request.getScopesList())));
    reply(out, IssuedKey.newBuilder().setKey(map(key.key())).setSecret(key.secret()).build());
  }

  @Override
  public void revokeKey(RevokeKeyRequest request, StreamObserver<InferenceDashboard> out) {
    reply(out, map(controller.revokeKey(validator.required("id", request.getId()))));
  }

  @Override
  public void setPrivacy(PrivacyRequest request, StreamObserver<InferenceDashboard> out) {
    reply(out, map(controller.setPrivacy(new InferenceDto.Privacy(request.getCommunityOptIn()))));
  }

  @Override
  public void validate(InferenceValidation request, StreamObserver<InferenceDecision> out) {
    var decision = controller.validate(GrpcAuthInterceptor.SERVICE_TOKEN.get(),
        GrpcAuthInterceptor.INFERENCE_KEY.get(), new InferenceDto.Validation(
            request.getVersion(), request.getRequestId(), request.getScope()));
    var response = InferenceDecision.newBuilder().setVersion(1).setAllowed(decision.allowed());
    if (decision.allowed()) {
      response.setSubjectId(decision.subjectId()).addAllPoolIds(decision.poolIds())
          .setRemainingRequests(decision.remainingRequests());
    } else {
      response.setReason(decision.reason());
    }
    reply(out, response.build());
  }

  private static InferenceKey map(InferenceDto.Key key) {
    var builder = InferenceKey.newBuilder().setId(key.id()).setName(key.name())
        .setCreatedAt(toProto(key.createdAt())).addAllScopes(key.scopes());
    if (key.revokedAt() != null) builder.setRevokedAt(toProto(key.revokedAt()));
    return builder.build();
  }

  private static InferenceDashboard map(InferenceDto.Dashboard dashboard) {
    return InferenceDashboard.newBuilder()
        .addAllKeys(dashboard.keys().stream().map(InferenceGrpcService::map).toList())
        .setCommunityOptIn(dashboard.communityOptIn()).addAllPoolIds(dashboard.poolIds())
        .setUsedRequests(dashboard.usedRequests()).setDailyLimit(dashboard.dailyLimit())
        .setResetsAt(toProto(dashboard.resetsAt())).build();
  }
}

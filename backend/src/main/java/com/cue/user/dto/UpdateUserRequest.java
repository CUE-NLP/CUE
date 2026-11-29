package com.cue.user.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@Schema(description = "내 정보 수정 요청. 닉네임만 바꿀 수 있다.")
public record UpdateUserRequest(
        @Schema(description = "새 닉네임 (최대 50자, 공백만 입력 불가, 앞뒤 공백은 제거)", example = "큐")
        @NotNull @Size(max = 50) @Pattern(regexp = "(?U)[^\\r\\n]*\\S[^\\r\\n]*") String nickname) {}

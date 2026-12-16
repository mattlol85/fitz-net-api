package org.fitznet.fitznetapi.dto.responses;

import java.util.List;

/** The tree's states (a read), or the states HubSpace accepted (a write). */
public record TreeStateListDto(List<TreeStateDto> states) {}

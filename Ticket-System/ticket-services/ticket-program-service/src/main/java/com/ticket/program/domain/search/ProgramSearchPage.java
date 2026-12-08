package com.ticket.program.domain.search;

import java.util.List;

/**
 * 节目搜索命中结果。
 */
public record ProgramSearchPage(List<ProgramSearchDocument> records, long total) {
}

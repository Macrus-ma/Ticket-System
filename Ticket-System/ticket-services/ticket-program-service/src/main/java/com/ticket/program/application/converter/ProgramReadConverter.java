package com.ticket.program.application.converter;

import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.StockLogDTO;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.program.domain.model.Program;
import com.ticket.program.domain.model.StockLog;
import com.ticket.program.domain.model.TicketCategory;
import com.ticket.program.domain.search.ProgramSearchDocument;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ProgramReadConverter {

    @Mapping(target = "categoryName", source = "categoryName")
    ProgramDTO toDTO(Program program, String categoryName);

    ProgramDTO toDTO(ProgramSearchDocument document);

    TicketCategoryDTO toDTO(TicketCategory category);

    StockLogDTO toDTO(StockLog stockLog);

    @Mapping(target = "title", defaultExpression = "java(\"\")")
    @Mapping(target = "subtitle", defaultExpression = "java(\"\")")
    @Mapping(target = "categoryName", expression = "java(categoryName == null ? \"\" : categoryName)")
    @Mapping(target = "cityName", defaultExpression = "java(\"\")")
    @Mapping(target = "venueName", defaultExpression = "java(\"\")")
    @Mapping(target = "posterUrl", defaultExpression = "java(\"\")")
    @Mapping(target = "description", defaultExpression = "java(\"\")")
    ProgramSearchDocument toDocument(Program program, String categoryName);
}

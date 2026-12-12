package com.ticket.program.application.converter;

import com.ticket.program.application.command.ProgramSaveCommand;
import com.ticket.program.application.command.TicketCategoryCommand;
import com.ticket.program.domain.model.Program;
import com.ticket.program.domain.model.TicketCategory;
import org.mapstruct.BeanMapping;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.MappingTarget;
import org.mapstruct.Named;
import org.mapstruct.NullValuePropertyMappingStrategy;
import org.mapstruct.ReportingPolicy;

import java.math.BigDecimal;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ProgramWriteConverter {

    @Mapping(target = "id", source = "id")
    @Mapping(target = "title", source = "command.title", qualifiedByName = "trim")
    @Mapping(target = "subtitle", defaultExpression = "java(\"\")")
    @Mapping(target = "cityName", defaultExpression = "java(\"\")")
    @Mapping(target = "venueName", defaultExpression = "java(\"\")")
    @Mapping(target = "posterUrl", defaultExpression = "java(\"\")")
    @Mapping(target = "description", defaultExpression = "java(\"\")")
    @Mapping(target = "minPrice", source = "minPrice")
    @Mapping(target = "maxPrice", source = "maxPrice")
    @Mapping(target = "status", source = "status")
    Program create(ProgramSaveCommand command, Long id, BigDecimal minPrice, BigDecimal maxPrice, int status);

    default Program edit(Program existing, ProgramSaveCommand command) {
        Program.ProgramBuilder builder = existing.toBuilder();
        applyChanges(command, builder);
        return builder.build();
    }

    @BeanMapping(nullValuePropertyMappingStrategy = NullValuePropertyMappingStrategy.IGNORE)
    @Mapping(target = "id", ignore = true)
    @Mapping(target = "title", qualifiedByName = "trim")
    void applyChanges(ProgramSaveCommand command, @MappingTarget Program.ProgramBuilder builder);

    @Mapping(target = "id", source = "id")
    @Mapping(target = "programId", source = "programId")
    @Mapping(target = "showTimeId", source = "showTimeId")
    @Mapping(target = "name", source = "command.name", qualifiedByName = "trim")
    @Mapping(target = "remainStock", source = "remainStock")
    @Mapping(target = "status", source = "status")
    @Mapping(target = "version", constant = "0")
    TicketCategory createCategory(TicketCategoryCommand command, Long id, Long programId, Long showTimeId,
                                  int remainStock, int status);

    @Named("trim")
    default String trim(String text) {
        return text.trim();
    }
}

package com.ticket.program.interfaces.assembler;

import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.program.application.command.ProgramGroupSaveCommand;
import com.ticket.program.application.command.ProgramSaveCommand;
import com.ticket.program.application.command.ProgramShowTimeSaveCommand;
import com.ticket.program.application.command.TicketCategoryCommand;
import com.ticket.program.domain.model.ProgramCategory;
import com.ticket.program.interfaces.dto.ProgramCardDTO;
import com.ticket.program.interfaces.dto.ProgramCategoryDTO;
import com.ticket.program.interfaces.dto.ProgramGroupSaveRequest;
import com.ticket.program.interfaces.dto.ProgramSaveRequest;
import com.ticket.program.interfaces.dto.ProgramShowTimeSaveRequest;
import com.ticket.program.interfaces.dto.TicketCategorySaveRequest;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 接口层组装器：只做协议模型与领域/应用模型的转换，不承载业务规则。
 */
@Component
public class ProgramAssembler {

    public ProgramCardDTO toCard(ProgramDTO source) {
        return new ProgramCardDTO(
                source.id(),
                source.title(),
                source.subtitle(),
                source.categoryId(),
                source.categoryName(),
                source.areaId(),
                source.cityName(),
                source.venueName(),
                source.showTime(),
                source.posterUrl(),
                source.minPrice(),
                source.maxPrice(),
                source.status()
        );
    }

    public ProgramCategoryDTO toCategoryDTO(ProgramCategory source) {
        return new ProgramCategoryDTO(source.id(), source.name(), source.sort());
    }

    public ProgramSaveCommand toCommand(ProgramSaveRequest request) {
        List<TicketCategoryCommand> categories = request.categories() == null
                ? List.of()
                : request.categories().stream().map(this::toCommand).toList();
        return new ProgramSaveCommand(
                request.title(),
                request.subtitle(),
                request.categoryId(),
                request.areaId(),
                request.cityName(),
                request.venueName(),
                request.showTime(),
                request.posterUrl(),
                request.description(),
                request.minPrice(),
                request.maxPrice(),
                request.status(),
                categories
        );
    }

    private TicketCategoryCommand toCommand(TicketCategorySaveRequest request) {
        return new TicketCategoryCommand(
                request.name(),
                request.price(),
                request.totalStock(),
                request.remainStock(),
                request.status()
        );
    }

    public ProgramGroupSaveCommand toCommand(ProgramGroupSaveRequest request) {
        return new ProgramGroupSaveCommand(request.name(), request.sort(), request.status());
    }

    public ProgramShowTimeSaveCommand toCommand(ProgramShowTimeSaveRequest request) {
        List<TicketCategoryCommand> categories = request.categories() == null
                ? List.of() : request.categories().stream().map(this::toCommand).toList();
        return new ProgramShowTimeSaveCommand(request.showTime(), request.status(), categories);
    }
}

package com.ticket.program.application.converter;

import com.ticket.program.application.command.ProgramSaveCommand;
import com.ticket.program.application.command.TicketCategoryCommand;
import com.ticket.program.domain.model.Program;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ProgramWriteConverterTest {

    private static final LocalDateTime SHOW_TIME = LocalDateTime.of(2027, 1, 1, 19, 30);

    private final ProgramWriteConverter converter = Mappers.getMapper(ProgramWriteConverter.class);

    @Test
    @DisplayName("新增节目：价格取票档最值，空文本归一为空串")
    void createsProgramWithCalculatedPricesAndDefaultText() {
        ProgramSaveCommand command = command(" 演出 ", null, null, BigDecimal.ONE, 2);

        Program program = converter.create(command, 11L, BigDecimal.TEN, BigDecimal.valueOf(20), 1);

        assertThat(program.id()).isEqualTo(11L);
        assertThat(program.title()).isEqualTo("演出");
        assertThat(program.showTime()).isEqualTo(SHOW_TIME);
        assertThat(program.subtitle()).isEmpty();
        assertThat(program.cityName()).isEmpty();
        assertThat(program.venueName()).isEmpty();
        assertThat(program.posterUrl()).isEmpty();
        assertThat(program.description()).isEmpty();
        assertThat(program.minPrice()).isEqualByComparingTo("10");
        assertThat(program.maxPrice()).isEqualByComparingTo("20");
        assertThat(program.status()).isEqualTo(1);
    }

    @Test
    @DisplayName("编辑节目：只更新传入字段，未传字段保留原值")
    void editsProvidedFieldsAndKeepsOmittedValues() {
        Program existing = converter.create(command("演出", "副标题", "简介", null, null),
                11L, BigDecimal.TEN, BigDecimal.valueOf(20), 2);

        Program edited = converter.edit(existing, command(" 新名称 ", "", null, BigDecimal.valueOf(12), null));

        assertThat(edited.id()).isEqualTo(existing.id());
        assertThat(edited.title()).isEqualTo("新名称");
        assertThat(edited.subtitle()).isEmpty();
        assertThat(edited.description()).isEqualTo("简介");
        assertThat(edited.minPrice()).isEqualByComparingTo("12");
        assertThat(edited.maxPrice()).isEqualByComparingTo("20");
        assertThat(edited.status()).isEqualTo(2);
    }

    @Test
    @DisplayName("新增票档：归属指定场次，余量未传时默认等于总库存")
    void createsCategoryInTheSelectedShowWithValidatedStock() {
        var command = new TicketCategoryCommand(" 看台票 ", BigDecimal.TEN, 5, null, null);
        var category = converter.createCategory(command, 21L, 11L, 31L, 4, 1);

        assertThat(category.id()).isEqualTo(21L);
        assertThat(category.programId()).isEqualTo(11L);
        assertThat(category.showTimeId()).isEqualTo(31L);
        assertThat(category.name()).isEqualTo("看台票");
        assertThat(category.totalStock()).isEqualTo(5);
        assertThat(category.remainStock()).isEqualTo(4);
        assertThat(category.version()).isZero();
    }

    private ProgramSaveCommand command(String title, String subtitle, String description, BigDecimal minPrice,
                                       Integer status) {
        return new ProgramSaveCommand(title, subtitle, 1L, 2L, null, null, SHOW_TIME, null, description,
                minPrice, null, status, List.of());
    }
}

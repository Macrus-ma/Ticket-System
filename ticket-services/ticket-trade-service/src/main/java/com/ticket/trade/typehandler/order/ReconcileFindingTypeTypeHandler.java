package com.ticket.trade.typehandler.order;

import com.ticket.trade.enums.order.ReconcileFindingType;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * 对账发现项类型映射。历史数据中未知枚举值回退为 UNKNOWN，避免旧转换器的容错能力丢失。
 */
public class ReconcileFindingTypeTypeHandler extends BaseTypeHandler<ReconcileFindingType> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, ReconcileFindingType parameter, JdbcType jdbcType)
            throws SQLException {
        ps.setString(i, parameter.name());
    }

    @Override
    public ReconcileFindingType getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return parse(rs.getString(columnName));
    }

    @Override
    public ReconcileFindingType getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return parse(rs.getString(columnIndex));
    }

    @Override
    public ReconcileFindingType getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return parse(cs.getString(columnIndex));
    }

    private ReconcileFindingType parse(String name) {
        if (name != null) {
            for (ReconcileFindingType value : ReconcileFindingType.values()) {
                if (value.name().equals(name)) {
                    return value;
                }
            }
        }
        return ReconcileFindingType.UNKNOWN;
    }
}

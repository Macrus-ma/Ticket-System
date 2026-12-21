package com.ticket.trade.typehandler.order;

import com.ticket.trade.enums.order.ReconcileSeverity;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * 对账级别映射。历史数据中未知或空值回退为 WARN，保持旧转换器行为。
 */
public class ReconcileSeverityTypeHandler extends BaseTypeHandler<ReconcileSeverity> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, ReconcileSeverity parameter, JdbcType jdbcType)
            throws SQLException {
        ps.setString(i, parameter.name());
    }

    @Override
    public ReconcileSeverity getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return parse(rs.getString(columnName));
    }

    @Override
    public ReconcileSeverity getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return parse(rs.getString(columnIndex));
    }

    @Override
    public ReconcileSeverity getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return parse(cs.getString(columnIndex));
    }

    private ReconcileSeverity parse(String name) {
        if (name != null) {
            for (ReconcileSeverity value : ReconcileSeverity.values()) {
                if (value.name().equals(name)) {
                    return value;
                }
            }
        }
        return ReconcileSeverity.WARN;
    }
}

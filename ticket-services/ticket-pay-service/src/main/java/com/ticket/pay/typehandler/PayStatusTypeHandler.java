package com.ticket.pay.typehandler;

import com.ticket.api.pay.enums.PayStatus;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedJdbcTypes;
import org.apache.ibatis.type.MappedTypes;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

@MappedTypes(PayStatus.class)
@MappedJdbcTypes(JdbcType.INTEGER)
public class PayStatusTypeHandler extends BaseTypeHandler<PayStatus> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, PayStatus parameter, JdbcType jdbcType)
            throws SQLException {
        ps.setInt(i, parameter.getCode());
    }

    @Override
    public PayStatus getNullableResult(ResultSet rs, String columnName) throws SQLException {
        int code = rs.getInt(columnName);
        return rs.wasNull() ? null : fromCode(code);
    }

    @Override
    public PayStatus getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        int code = rs.getInt(columnIndex);
        return rs.wasNull() ? null : fromCode(code);
    }

    @Override
    public PayStatus getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        int code = cs.getInt(columnIndex);
        return cs.wasNull() ? null : fromCode(code);
    }

    private PayStatus fromCode(int code) {
        for (PayStatus status : PayStatus.values()) {
            if (status.getCode() == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("未知支付单状态：" + code);
    }
}

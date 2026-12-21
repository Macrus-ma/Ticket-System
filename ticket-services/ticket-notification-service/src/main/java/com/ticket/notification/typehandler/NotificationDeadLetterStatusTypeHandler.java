package com.ticket.notification.typehandler;

import com.ticket.notification.enums.NotificationDeadLetterStatus;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedTypes;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * 死信处理状态使用整数 code 落库；空值沿用原转换逻辑视为待处理。
 */
@MappedTypes(NotificationDeadLetterStatus.class)
public class NotificationDeadLetterStatusTypeHandler extends BaseTypeHandler<NotificationDeadLetterStatus> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, NotificationDeadLetterStatus parameter,
                                    JdbcType jdbcType) throws SQLException {
        ps.setInt(i, parameter.code());
    }

    @Override
    public NotificationDeadLetterStatus getNullableResult(ResultSet rs, String columnName) throws SQLException {
        int code = rs.getInt(columnName);
        return NotificationDeadLetterStatus.fromCode(rs.wasNull() ? null : code);
    }

    @Override
    public NotificationDeadLetterStatus getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        int code = rs.getInt(columnIndex);
        return NotificationDeadLetterStatus.fromCode(rs.wasNull() ? null : code);
    }

    @Override
    public NotificationDeadLetterStatus getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        int code = cs.getInt(columnIndex);
        return NotificationDeadLetterStatus.fromCode(cs.wasNull() ? null : code);
    }
}

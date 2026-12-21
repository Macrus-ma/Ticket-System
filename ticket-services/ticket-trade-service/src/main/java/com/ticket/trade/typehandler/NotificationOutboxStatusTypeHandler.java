package com.ticket.trade.typehandler;

import com.ticket.trade.enums.notification.NotificationOutboxStatus;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedTypes;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * 通知发件箱状态以整数 code 落库；未知历史值沿用领域规则视为待投递。
 */
@MappedTypes(NotificationOutboxStatus.class)
public class NotificationOutboxStatusTypeHandler extends BaseTypeHandler<NotificationOutboxStatus> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, NotificationOutboxStatus parameter,
                                    JdbcType jdbcType) throws SQLException {
        ps.setInt(i, parameter.code());
    }

    @Override
    public NotificationOutboxStatus getNullableResult(ResultSet rs, String columnName) throws SQLException {
        int code = rs.getInt(columnName);
        return NotificationOutboxStatus.fromCode(rs.wasNull() ? null : code);
    }

    @Override
    public NotificationOutboxStatus getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        int code = rs.getInt(columnIndex);
        return NotificationOutboxStatus.fromCode(rs.wasNull() ? null : code);
    }

    @Override
    public NotificationOutboxStatus getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        int code = cs.getInt(columnIndex);
        return NotificationOutboxStatus.fromCode(cs.wasNull() ? null : code);
    }
}

package com.ticket.notification.typehandler;

import com.ticket.notification.enums.NotificationDeliveryStatus;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedTypes;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * 通知投递状态使用整数 code 落库；空值沿用原转换逻辑视为待投递。
 */
@MappedTypes(NotificationDeliveryStatus.class)
public class NotificationDeliveryStatusTypeHandler extends BaseTypeHandler<NotificationDeliveryStatus> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, NotificationDeliveryStatus parameter,
                                    JdbcType jdbcType) throws SQLException {
        ps.setInt(i, parameter.code());
    }

    @Override
    public NotificationDeliveryStatus getNullableResult(ResultSet rs, String columnName) throws SQLException {
        int code = rs.getInt(columnName);
        return NotificationDeliveryStatus.fromCode(rs.wasNull() ? null : code);
    }

    @Override
    public NotificationDeliveryStatus getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        int code = rs.getInt(columnIndex);
        return NotificationDeliveryStatus.fromCode(rs.wasNull() ? null : code);
    }

    @Override
    public NotificationDeliveryStatus getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        int code = cs.getInt(columnIndex);
        return NotificationDeliveryStatus.fromCode(cs.wasNull() ? null : code);
    }
}

package com.ticket.notification.typehandler;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.ticket.notification.enums.NotificationDeadLetterStatus;
import com.ticket.notification.enums.NotificationDeliveryStatus;
import org.apache.ibatis.type.TypeHandler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationStatusTypeHandlerTest {

    @Test
    @DisplayName("整数状态枚举处理器按包注册到 MyBatis，读写均为 code")
    void registersByPackageAndMapsIntCode() throws Exception {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.getTypeHandlerRegistry().register(
                "com.ticket.notification.typehandler");

        TypeHandler<NotificationDeliveryStatus> deliveryHandler =
                configuration.getTypeHandlerRegistry().getTypeHandler(NotificationDeliveryStatus.class);
        TypeHandler<NotificationDeadLetterStatus> deadLetterHandler =
                configuration.getTypeHandlerRegistry().getTypeHandler(NotificationDeadLetterStatus.class);
        assertThat(deliveryHandler).isInstanceOf(NotificationDeliveryStatusTypeHandler.class);
        assertThat(deadLetterHandler).isInstanceOf(NotificationDeadLetterStatusTypeHandler.class);

        assertThat(deliveryHandler.getResult(resultSet(NotificationDeliveryStatus.SENT.code()), "status")).
                isEqualTo(NotificationDeliveryStatus.SENT);
        assertThat(deadLetterHandler.getResult(resultSet(NotificationDeadLetterStatus.REPLAYED.code()), "status")).
                isEqualTo(NotificationDeadLetterStatus.REPLAYED);
        assertThat(deliveryHandler.getResult(resultSet(null), "status")).
                isEqualTo(NotificationDeliveryStatus.PENDING);
        assertThat(deadLetterHandler.getResult(resultSet(null), "status")).
                isEqualTo(NotificationDeadLetterStatus.PENDING);

        List<Integer> written = new ArrayList<>();
        deliveryHandler.setParameter(preparedStatement(written), 1, NotificationDeliveryStatus.FAILED, null);
        deadLetterHandler.setParameter(preparedStatement(written), 2, NotificationDeadLetterStatus.REPLAYED, null);
        assertThat(written).containsExactly(NotificationDeliveryStatus.FAILED.code(),
                NotificationDeadLetterStatus.REPLAYED.code());
    }

    private ResultSet resultSet(Integer code) {
        return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getInt" -> code == null ? 0 : code;
                    case "wasNull" -> code == null;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private PreparedStatement preparedStatement(List<Integer> written) {
        return (PreparedStatement) Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "setInt" -> {
                        written.add((Integer) args[1]);
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}

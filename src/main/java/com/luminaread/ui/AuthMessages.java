package com.luminaread.ui;

import com.luminaread.service.YandexAuthException;

final class AuthMessages {
    private AuthMessages() {}

    static String failure(Throwable error) {
        if (!(error instanceof YandexAuthException failure)) {
            return "Не удалось завершить действие. Повторите попытку.";
        }
        return switch (failure.reason()) {
            case CONFIGURATION -> "Проверьте Client ID и адрес перенаправления в настройках приложения Яндекс ID.";
            case CALLBACK -> "Не удалось запустить локальное подтверждение входа. Повторите попытку.";
            case CALLBACK_BUSY -> "Локальный порт входа занят. Закройте другую копию LuminaRead и повторите вход.";
            case CALLBACK_TIMEOUT -> "Подтверждение из браузера не пришло вовремя. Начните вход заново.";
            case BROWSER -> "Не удалось открыть браузер. Проверьте браузер по умолчанию и повторите вход.";
            case NETWORK -> "Не удалось связаться с Яндексом. Проверьте подключение и повторите попытку.";
            case TIMEOUT -> "Яндекс не ответил вовремя. Повторите попытку.";
            case PROVIDER -> switch (failure.providerStatus()) {
                case 429 -> "Слишком много запросов к Яндексу. Повторите вход позже.";
                case 500, 502, 503, 504 -> "Сервис Яндекс ID временно недоступен. Повторите вход позже.";
                default -> "Яндекс отклонил запрос. Проверьте доступ LuminaRead к аккаунту и повторите вход.";
            };
            case REAUTH_REQUIRED -> "Яндекс не подтвердил вход. Начните вход заново в браузере.";
            case PROTOCOL -> "Яндекс прислал неожиданный ответ. Повторите попытку позже.";
            case STORE_READ -> "Не удалось прочитать сохранённый вход. Можно войти снова или удалить сохранённые данные.";
            case STORE_SAVE -> "Не удалось сохранить данные входа. Проверьте доступ к хранилищу или войдите без сохранения.";
            case STORE_DELETE -> "Не удалось удалить прежние данные входа. Разблокируйте системное хранилище и повторите действие.";
            case LOGOUT_INTERRUPTED -> "Выход прерван. Повторите попытку.";
        };
    }
}

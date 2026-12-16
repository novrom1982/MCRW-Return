# MCRW-Return

Плагин для прокси **Velocity 4.3.1** (`Java 25+`), который автоматически возвращает авторизованного через **AuthMeVelocity** игрока на его последний сервер.

### Функции
- **Возврат на последний игровой сервер:** запоминает последний активный сервер игрока и после успешной авторизации через **AuthMeVelocity** на узле `auth` автоматически перенаправляет его обратно (например, на `survival` или `mini-games`).
- **Защита от модов и чит-клиентов на границе прокси (`ClientGuard`):**
  - Перехватывает оригинальный `minecraft:brand` при подключении к Velocity, разрешая только `vanilla` и `optifine`.
  - Сканирует регистрируемые каналы (`minecraft:register`) и отсекает сторонние плагин-каналы модов (Fabric, Forge, NeoForge, Quilt, Litematica, Xaero's Minimap и др.).
  - Поддерживает право обхода `sentryfix.bypass.client`.

### Команды
- `/mcrwreturn` — ручной возврат на последний сохранённый сервер.

## Требования

- **Velocity:** 3.4.0+ / 4.3.1+
- **Java:** 21+ (протестировано на Java 27)
- **AuthMeVelocity:** 6.0.2+

## Установка и сборка

1. Соберите проект: `mvn clean package`
2. Перенесите `target/MCRW-Return-1.0.3.jar` в папку `plugins/` на Velocity.
3. В конфиге `plugins/authmevelocity/config.yml` укажите `loginServer: ''`.
4. Перезапустите прокси.

Разработано специально для проекта **[MC Real World](http://mcrealworld.ru)**.

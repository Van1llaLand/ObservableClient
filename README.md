# Observable Client

Клиентский мод от **1VicTim1** для сервера ExoLeaf с ObservableBridge. Меню запускает замер, отображает состояние и показывает результаты над сущностями и блоками. Готовый отчёт открывается по ссылке. При отсутствии ссылки мод сохраняет JSON в `observable_profiles`.

## Установка

Выберите JAR для своей версии Minecraft. Поддерживаемые цели сборки: **26.2**, **26.3** и **26.4.1**. Установите Fabric Loader **0.20.1** или новее, соответствующий версии игры Fabric API и Fabric Language Kotlin **1.14.4+kotlin.2.5.0** или новее. Используйте Java **25** или новее.

В настройках клавиш Minecraft найдите раздел **Observable** и назначьте клавишу действия **Показать меню**. Для запуска замера нужно разрешение на сервере.

## Сборка

```sh
./gradlew build
./gradlew build -Pminecraft_version=26.2
./gradlew build -Pminecraft_version=26.4.1
```

По умолчанию собирается версия для Minecraft 26.3. Готовые JAR находятся в `build/libs/`.

## Исходный проект

Лицензия MPL-2.0. Интерфейс и формат сообщений происходят из [Observable](https://github.com/tasgon/observable). База для обновления клиента — [порт ElytraServers на 26.1.2](https://github.com/ElytraServers/observable/tree/26.1.2).

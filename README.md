# P2P-network
The Group Project — P2P Network

### Команда проекта

1. Моисеев Никита Денисович (25215)
2. Кулинич Данил Дмитриевич (25215)
3. Черкашин Артем Вадимович (25215)

**Куратор:** Мокин Константин Юрьевич

### Артефакты проекта

* [Vision проекта](https://github.com/P2P-Network-NSU/P2P-Network/wiki/Vision)
* [Спецификация протокола](https://github.com/P2P-Network-NSU/P2P-Network/wiki/Protocol-Specification)
* [Обзор и сравнение сетевых протоколов](https://github.com/P2P-Network-NSU/P2P-Network/wiki/Protocol-Overview-and-Comparison)
* [Пользовательский интерфейс приложения](https://github.com/P2P-Network-NSU/P2P-Network/wiki/UI-Design)

## Запуск

Нужен JDK 26. Команды выполняются из корня проекта.
В Windows PowerShell нужно заменить `./gradlew` на `.\gradlew.bat`.

### Деморежим

```bash
./gradlew :client-app:run --args="--demo"
./gradlew :client-app:run --args="--demo=slow"
./gradlew :client-app:run --args="--demo=error"
```

Текущие сценарии: можно открыть «Каталог сети» и нажать «Обновить каталог». Первый режим покажет два файла,
второй задержит ответ примерно на 1,5 секунды, третий покажет ошибку.

### Запуск с трекером

```bash
./gradlew :tracker-server:run
```

В другом терминале нужно запустить клиент.

```bash
./gradlew :client-app:run --args="--trackerHost=127.0.0.1 --trackerPort=45500 --peerHost=127.0.0.1 --peerPort=6881"
```

Для запуска на разных ПК нужно указать адрес трекера в `--trackerHost` и адрес
своего ПК в `--peerHost`. Для прямого скачивания нужно добавить файл на раздающем ПК
через «Мои файлы», а на втором ПК ввести в «Загрузки» имя файла, адрес и порт раздающего.

Для запуска на одном ПК нужно указать адреса `--trackerHost=localhost` и `--peerHost=localhost`.

Папки `shared`, `downloads`, `settings` и `temp` находятся в `~/.p2p-client-NSU`.
Деморежим использует отдельную папку `~/.p2p-client-NSU/demo`.

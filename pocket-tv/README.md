# SV Pocket

Отдельное приложение для Android TV с root: интерфейс к установленному [Zapret Pocket от sevcator](https://github.com/sevcator/zapret-pocket). Пакет `com.slawa99.pockettv`; старое приложение Zaprett не заменяется.

## Проверка официального YouTube в 1.4.5

Если работают только Shorts, в разделе «Диагностика» выберите «Проверить YouTube TV». Откройте один Shorts и после возвращения отметьте «Shorts работает». Затем нажмите «Проверить YouTube TV» ещё раз, запустите обычное видео и выберите результат. В «Отчёт YouTube TV» попадут оба запуска и новые типы сообщений. Сохраните тот же профиль YouTube. Сравнение действует для следующей завершённой проверки в течение 15 минут на той же сети, загрузке устройства, версии YouTube, стратегии и режиме TCP. Успешный Shorts не подтверждает обычное воспроизведение и не меняет точку возврата.

OPENED означает, что Android сообщил о создании компонента декодера. Это не подтверждает вывод кадров. Новые коды определяются сравнением категорий, без вычитания количества строк. Если журнал одной из проверок недоступен, сравнение кодов пропускается.

В отчёте версии 1.4.4 в DECODE попадали любые строки MediaCodec со словом failed. Теперь отдельно считаются попытки запасного декодера, предупреждения при работе с поверхностью и при освобождении ресурсов. Они не скрывают другие варианты подключения. Строки с явной ошибкой считаются по этапу и по формату, если он указан в той же строке. Один случай может дать несколько сообщений и категорий. По счётчику нельзя определить число неудачных роликов.

Перед ручной проверкой SV Pocket декодирует по три выходных буфера с разными временными метками из образцов H.264, VP9, AV1, AAC и Opus. Проверка не требует сети, запускается в отдельном процессе и занимает до 14 секунд. Тестовые полосы 720p и тон 48 кГц создаёт скрипт `tests/make_codec_samples.sh`. Изображение и звук не выводятся. Основной подбор, запуск с главного экрана и автоматические процессы эти тесты не запускают.

В строке «Без сети» OK означает успешное декодирование образца. HW и SW обозначают аппаратную и программную реализацию по сведениям Android. NO_DECODER означает, что для образца не найден подходящий декодер. EXTRACT означает, что контейнер не прочитан. OPEN, CONFIG, START и OUTPUT указывают на этап сбоя. TIMEOUT означает, что закончилось время, CRASH — прервался процесс, SKIP — образец не проверен. Отсутствие AV1 само по себе допустимо. Успех образца не проверяет вывод через HDMI, защиту контента или доступ к потоку в официальном приложении.

В разделе «Диагностика» выберите «Проверить YouTube TV». Требуются запущенный v74-sv1 и официальный клиент для Android TV. При первом запуске проверки стратегия останется прежней. Перезапустится только YouTube, его данные сохранятся. Откройте обычное видео, вернитесь в течение пяти минут и выберите результат. Если после нажатия OK на чёрном экране появилась ошибка, выберите «Ошибка плеера».

После ответа SV Pocket читает только записи официального клиента за время проверки, если Android разрешает доступ и идентификатор приложения уникален. В разделе «Отчёт YouTube TV» доступны типы и частота сообщений, версия клиента, стратегия и сведения о режиме TCP. Счётчики UDP накопительные. Отдельная запись в журнале может относиться к фоновому запросу. Сами строки Android в отчёт не включаются. Отправка отчёта вручную. При отмене чтения журнала нет.

При ошибке подключения или неизвестной причине кнопка «Другие варианты для YouTube TV» предлагает до пяти вариантов с разными правилами TCP для Google из установленного каталога. Список учитывает сохранённые сетевые оценки, если они доступны. Одинаковые правила пропускаются. Смена стратегии по кнопке «Включить и проверить» действует на всю приставку и сохраняется. При необходимости нажмите «Вернуть прежнюю стратегию». При отмене ответа новая стратегия остаётся включённой. Новый подбор или автоматическое переключение не запускаются.

Успех встроенного плеера, подтверждение в SmartTube и ответ об официальном клиенте учитываются отдельно. Старую общую отметку об успехе нельзя однозначно привязать к приложению, поэтому при обновлении её не засчитываем за подтверждение YouTube. Выбор стратегии и сетевой рейтинг сохраняются.

## YouTube на Android TV в 1.4.3

Замена APK больше не запускает SV Pocket в фоне. Удалены обработчик обновления пакета, фоновое задание Android и разрешение на получение уведомления о загрузке. Существующий быстрый запуск самого модуля и его настройка сохраняются. Если автоматический режим разрешён, а ускорение ещё не применено, SV Pocket проверит его при открытии. При занятом модуле повторная проверка происходит при следующем обновлении состояния с открытым приложением. Описание фоновой задачи в истории ниже относится к старым версиям.

При обновлении старое задание на автоматический переход от сети к видеотесту снимается. Рейтинг остаётся доступен, восстановление после незавершённого временного переключения сохраняется. На главной и в подборе видно, если результат получен при прошлой загрузке или в другой сети.

Пока SV Pocket применяет стратегию или перепроверяет состояние, кнопка «Открыть YouTube» ждёт ответа модуля. После обновления можно оставить рабочую стратегию и открыть приложение с главной. Повторять подбор не требуется.

Если встроенный плеер работает, а в YouTube для Android TV пропали обложки или видео, откройте «Диагностика» → «YouTube через TCP». В основном профиле на v74-sv1 после подтверждения Pocket ограничит QUIC для пакета `com.google.android.youtube.tv` штатной настройкой `config/quic-block`, перезапустит текущую стратегию и откроет клиент заново. SV Pocket проверяет установку правил для UID и сохраняет исходную настройку. При ошибке проверки он пытается её восстановить. Чужой список пакетов и глобальный режим приложение не заменяет. Обход по-прежнему управляется модулем.

Настройка сохраняется в модуле и после удаления APK. Для отмены перед сменой версии нажмите «YouTube через TCP · Включено» → «Вернуть режим». В отчёт диагностики добавлены данные о DNS, маршрутах и счётчиках сетевых правил. Итоговое качество оценивайте в самом YouTube на приставке.

## Проверка на приставке в 1.4.2

Если после обновления перестали загружаться обложки или видео на уже работающей стратегии, откройте «Диагностика» и выберите «Перезапустить … и YouTube». После подтверждения SV Pocket применит текущую стратегию прямым вызовом модуля, как в версии 1.2.13. Затем приложение закроет YouTube для Android TV и откроет его заново. Данные и аккаунт сохранятся. Подбор не запускается. Обычная кнопка «Открыть YouTube» по-прежнему запускает приложение без принудительной остановки.

Для v74-sv1 дополнительно сверяем имя стратегии в настройках с записью запущенного процесса. При расхождении в диагностике видны оба имени. Выбор запоминается перед сменой, чтобы можно было вернуться к прежней стратегии. Отрицательный ответ после просмотра снимает отметку об успешной проверке.

Встроенный тест теперь требует 20 секунд воспроизведения подряд и двух загруженных обложек. Предпочтение получают стратегии без подгрузок, далее учитывается время до начала непрерывного отрезка. После автоматического включения победителя плеер и обложки проверяются повторно. При неудаче приложение возвращает исходную настройку. Прохождение встроенного теста не гарантирует воспроизведение в отдельном приложении YouTube. Сетевой рейтинг прежней версии можно использовать повторно.

## Видеотест в 1.4.1

После начала воспроизведения у ролика есть до 10 секунд на возобновление после подгрузки. Плеер остаётся открытым, а отсчёт 20 секунд начинается заново. Для сравнения сохраняется время первого старта. На запуск отведено 35 секунд, на всю попытку до 65 секунд.

Если все пять первых попыток завершились из-за ожидания старта или остановки видео, приложение один раз повторит эту группу на резервном ролике. При обычном подборе нужны пять успешно проверенных стратегий. Для быстрого восстановления по-прежнему достаточно одной.

Если старая проверка прерывалась на первых секундах и не было ни одного успеха, запустите «Подбор» → «Только видеотест». Приложение начнёт с первых кандидатов сохранённого сетевого рейтинга. В отчёте видны длительность лучшего непрерывного отрезка, причина сброса таймера и время этапов переключения.

## Восстановление YouTube и интерфейс 1.4.0

Кнопка «Исправить YouTube» на главной и в диагностике проверяет сеть и состояние модуля. При работающем сервисе она запускает ролик без перезапуска. При сбое один раз повторяет проверку с перезапуском. Затем пробует проверенные варианты из актуального каталога, всего до пяти разных стратегий с учётом текущей. Останавливается на первой стратегии, которая воспроизвела 20 секунд без пауз. Полный подбор запускает пользователь.

Обычный видеотест по-прежнему сравнивает пять успешных воспроизведений. У восстановления отдельная запись в журнале. Возврат прежней настройки при отмене учитывает исходное состояние сервиса. Если YouTube отказал в доступе к обоим роликам, оценка стратегии не выставляется.

## SmartTube и отдельный видеотест в 1.3.2

С главной и из помощи можно открыть SmartTube Stable, Beta, F-Droid и старые сборки. SV Pocket ищет ярлык Android TV, затем обычный ярлык. Если совпало только название приложения, перед запуском показывается имя пакета.

В «Подборе» и «Стратегиях» есть отдельная кнопка «Только видеотест». Когда сохранены все результаты YouTube для текущего каталога, она запускает видео по рейтингу даже после прерывания процесса. Без полного рейтинга сначала проверяется выбранная стратегия, затем остальные из действующего каталога. Повторный запуск после прерывания требует подтверждения. Автоматический переход от сети к видео по-прежнему требует полного успешного отчёта.

## Проверка и восстановление в 1.3.1

После ручной смены стратегии SV Pocket проверяет, запущен ли сервис. При ошибке приложение пытается вернуть прежний выбор и состояние сервиса. Внешний выбор сохраняется.

Для автоматического видеотеста нужен полный сетевой отчёт. При пропуске строки, дублировании результата или ошибке восстановления доступные данные остаются в списке. Во время воспроизведения приложение учитывает короткие остановки между опросами плеера. При смене сети или исходной стратегии проверка роликов начинается заново.

## Интерфейс Android TV 1.3.0

На главной видны состояние обхода, текущая стратегия и результат видеотеста. При включённом обходе кнопка OK открывает YouTube. Стрелка вниз переводит фокус на быстрые действия. Перемещайтесь между ними стрелками влево и вправо.

«Подбор» доступен из бокового меню и с главной. По сохранённому сетевому рейтингу можно сразу запустить видеотест. В списке результатов стрелка вправо возвращает к первой строке. После пяти успешных проверок приложение заканчивает текущую группу и показывает победителя.

## Оформление 1.0.4

Иконки используют вертикальную композицию: логотип воспроизведения по центру, широкая надпись SV Pocket под ним. Заголовки в боковом меню и разделе «О приложении» используют фирменный прозрачный wordmark с серебристой S и бирюзовой V. Изображения масштабируются с сохранением пропорций; название доступно также через contentDescription.

### Оформление 1.0.3

Название приложения — SV Pocket, подзаголовок — «от мастера Святослава». Версия без отметки test отображается внизу бокового меню и берётся из BuildConfig. Квадратная иконка использует предоставленный пользователем рисунок; баннер Android TV адаптирован из него встроенным Imagegen (широкая композиция с кнопкой воспроизведения, щитом и надписью SV Pocket). Кнопки внешних ссылок убраны из раздела «О приложении».

Идентификатор пакета, каталог данных и постоянный ключ подписи сохранены: обновление устанавливается поверх 1.0-test2.

## Установка и использование

1. Установите модуль **Zapret Pocket** через Magisk, включите и перезагрузите приставку. Остановите другие модули обхода перед использованием Pocket.
2. Установите APK SV Pocket и предоставьте ему root в Magisk.
3. В «Подборе» выберите YouTube или стандартные сервисы Pocket. Проверяется **весь каталог установленного модуля**, включая его nfqws2-варианты. Неподдерживаемый движок отмечается как пропущенный.
4. Выберите строку результата и «Выбрать и перезапустить». Затем проверьте видео в YouTube/SmartTube.

Команды проверены по исходникам Pocket v71. Для старых версий без `@@TESTING`/`@@RESULT` приложение показывает требование обновить модуль, не пытаясь угадать прогресс.

## Возможности и ограничения

- Старт, остановка и перезапуск сервиса Pocket; автозапуск обеспечивает сам Magisk-модуль.
- Каталог читается из `/data/adb/modules/zapret/strategy`; отдельное скачивание каждой стратегии не требуется.
- Запускается штатный **`zapret test`**. Профиль YouTube передаёт четыре адреса YouTube, профиль «Все сервисы» использует стандартные адреса Pocket. Дополнительные DPI-пробы выполняются самим Pocket.
- Рейтинг — доля успешных HTTP/TLS-проб из структурированных результатов Pocket, с отдельными числами по HTTP, TLS 1.2, TLS 1.3. **Это не тест воспроизведения видео** и не гарантия работы на другом провайдере. Дополнительные оценки Pocket остаются в журнале, не смешиваясь с процентом.
- Порядок и оценки сохраняются до нового подбора, в том числе после закрытия приложения. Активный выбор не меняется автоматически по баллам.
- Фоновый root-процесс продолжает проверку при закрытии APK. Перезагрузка приставки прерывает подбор; уже полученные результаты остаются. PID проверяется вместе со временем запуска и ID загрузки системы, чтобы не остановить другой процесс.
- На завершении/отмене останавливается тестовый стек и восстанавливается прежнее состояние сервиса. Не запускайте второй тестер из терминала/WebUI параллельно.
- Все root-команды выполняются вне UI-потока. Команды/имена экранируются; посторонний модуль с таким же ID отклоняется.
- Журнал доступен на экране, копируется с подтверждением и отправляется файлом .txt в выбранное приложение.

APK не содержит движки или стратегии Pocket и не является официальным приложением sevcator. Первая установка модуля выполняется через Magisk; начиная с SV Pocket 1.1.0 обновить установленный модуль можно из приложения. CI выдаёт APK с временной debug-подписью для проверки. Перед передачей пользователю, начиная с test2, APK подписывается постоянным ключом Pocket TV вне CI. Ключ и его резервная копия хранятся приватно вне репозитория. Будущие обновления должны подписываться этим же ключом. Ключ первой версии test1 не сохранился, поэтому переход test1 → test2 требует переустановки только APK; модуль Pocket и его выбранная стратегия остаются.

### Исправление curl в 1.0-test2

В упаковке Pocket v71 curl берётся из пакета Termux без его динамических библиотек. На Android без этих библиотек тестер останавливается до первой стратегии. APK теперь включает собственный curl 8.22.0 с OpenSSL 3.5.8, собранный Android NDK для arm64-v8a, armeabi-v7a, x86_64 и x86. libcurl и OpenSSL включены в исполняемый файл; зависимости от Termux отсутствуют. Исходные архивы закреплены SHA-256 в `scripts/build-curl.sh`, лицензии включаются в APK.

Перед новым подбором приложение проверяет встроенный curl и выбор через штатную функцию `resolve_downloader` Pocket. Рабочий резервный curl находится только в `/data/adb/pocket-tv/runtime` и доступен тестеру через PATH; файлы модуля не заменяются. Для TLS используются доверенные сертификаты Android, экспортированные в PEM. Проверка сертификатов включена.

Если подготовка не проходит, сервис и предыдущая сессия не изменяются. Техническая причина сохраняется в журнале. После завершения или ошибки плашка больше не обещает продолжение подбора.

## Сборка

Независимый Gradle-проект. CI сначала собирает собственный curl, затем APK. Для локальной сборки нужны NDK 27.2.12479018, CMake, Ninja и Perl:

```sh
for abi in arm64-v8a armeabi-v7a x86_64 x86; do bash pocket-tv/scripts/build-curl.sh "$abi"; done
cd pocket-tv && ../gradlew testDebugUnitTest assembleDebug
```

Проверки: unit-тесты парсинга и рейтинга; интеграционные тесты реального shell-моста; воспроизведение ошибки оригинального curl v71 и проверка резерва через настоящий resolver Pocket на Android 14; HTTPS с TLS 1.2/1.3 и отклонением недоверенного сертификата; тест кнопок пульта, сохранения результатов и сообщений об ошибке. Тестовый модуль не меняет firewall. Реальное ядро приставки, Magisk, NFQUEUE и работа видео требуют проверки на устройстве.

## SV Pocket 1.2.5 — автоматический быстрый запуск

Если SV Store установил APK поверх прежней версии, системное событие Android
ставит разовую задачу, даже когда экран приложения закрыт. При уже выданном
доступе Magisk она включает быстрый запуск в оригинальных Pocket 71/72.
Задача не запускает и не перезапускает обход; стратегию и рейтинг не меняет.
При занятом модуле она откладывается с ограниченным числом повторов. При отказе
в root фоновая задача не повторяет запросы. Обычная проверка при открытии
приложения подхватывает настройку (в том числе после выдачи доступа).
Отключённый, ожидающий удаления или неизвестный модуль она не меняет.

В **Настройки → Расширенные настройки** можно вернуть обычный запуск.
Выбор сохраняется после обновлений приложения. Фоновая установка нового APK
самим магазином и первый запуск Magisk-модуля остаются отдельными операциями.

## SV Pocket 1.2.4 — быстрый запуск на приставке

В версии 1.2.4 в разделе **Настройки → Быстрый запуск обхода** можно было включить
ускорение штатного запуска Pocket v71/v72. Это настройка установленного модуля:
она действует и в Magisk после перезагрузки, когда приложение закрыто.
Новая служба и фоновый опрос не устанавливаются. В 1.2.4 по умолчанию режим был выключен.

- Модуль по-прежнему ждёт завершения загрузки Android. Для Ethernet и Wi-Fi
  достаточно дважды с интервалом в секунду увидеть тот же рабочий маршрут
  ядра, исходный адрес и поднятый линк. Это признак готовности сети для запуска
  сервиса, а не подтверждение доступа в интернет или воспроизведения видео.
- Если маршрут подтвердить нельзя, остаются штатные внешние адреса. Запросы
  чередуются, их длительность входит в общий бюджет ожидания 120 с. Инициализация
  самого модуля, необязательная загрузка пользовательских списков и работа Magisk
  тоже могут занимать время. Они не входят в замер сетевого ожидания.
- Переключатель доступен только для двух проверенных выпусков с точной контрольной
  суммой common.sh. Запись атомарная, оригинал остаётся целиком в начале файла;
  отключение восстанавливает его байт в байт, с проверкой суммы и прав. При замене
  файлов обновлением настройку проверяют заново; неизвестные файлы не меняются.
- В журнале есть способ и длительность последнего ожидания, с идентификатором
  загрузки. Если Magisk не запустил модуль вообще, эта настройка его не подменяет.
- Каталог выводится одним пакетом. При выборе уже сохранённой стратегии не
  вызывается меню выбора модуля; остановленный обход запускается без лишней
  остановки. Явный повторный запуск работающего обхода по-прежнему доступен.

## SV Pocket 1.2.3 — cold startup status

- Reading status no longer sources Pocket `common.sh`, invokes its CLI, migrates
  its layout, or repeatedly scans processes with `pgrep`. One bounded Android
  process snapshot determines stopped/degraded/running using the module supervisor
  and nfqws process names. No startup/stop/network commands run during inspection.
  If the installed catalog is not initialized yet, bundled strategy files are
  read directly from the original directory without triggering a migration.
- Non-interactive root commands close their stdin immediately. If a command still
  times out, its last confirmed stage and partial response are retained in the
  diagnostic log, with a brief explanation in the interface.
- The journal includes boot uptime, module/strategy, boot-script presence, and
  any still-running module startup command. The boot flag reflects the actual
  service.sh file instead of an unconditional success value. This release does
  not install a second boot service or change the module's startup policy.
- Tests cover EOF-dependent shell commands, root-vs-module timeout diagnostics,
  process classification, a hanging process reader, and cold inspection of full
  original Pocket v71/v72 archives on Android 14 without modifying their files.
- This removes blocking paths and improves diagnosis; the exact failing stage on
  the reported Tanix/Magisk device was not available in the old 1.2.2 error.

## SV Pocket 1.2.2 — status and cancellation responsiveness

- Startup reads module, updater and tester state in one root invocation. For an
  initialized Pocket layout, process predicates replace the migrating CLI status
  command. Catalog hashing uses one batch with the previous fingerprint format.
- Cancellation has an independent executor and acknowledges the cancel flag
  without inspecting the catalog. Late status reads cannot undo that acknowledgement.
- The runner signals its verified, isolated tester process group immediately,
  gives it four seconds to exit, then forces termination if needed. Pocket still
  performs cleanup and restoration; network-dependent service startup can take time.
- The interface distinguishes stopping network tests, cleanup, restarting the
  previous service, and completion. Saved results and original strategy names remain.
- Regression coverage includes stale status/cancel races, cancellation during a
  blocked read, stubborn tester children, restoration, and catalog fingerprint compatibility.

## SV Pocket 1.2.1 — remote navigation fix

The test actions have explicit left/right navigation: YouTube → All services →
Stop (when enabled). Left returns to the sidebar only from the first available
action. Down enters the results; Up from the first result returns to the last
enabled action. Returning from the sidebar restores the previous control, and
opening the test screen initially focuses YouTube. Strategy names, results and
module commands are unchanged. Android instrumentation covers these transitions
with completed results, an empty test, and a running test.

## SV Pocket 1.2.0 — visual design

Native graphite/turquoise surfaces, silver SV branding, consistent action icons and
glass/metal status emblems implement the approved visual concept. The selected
navigation section has a left indicator; the remote's focused control has a separate
outline. Module/strategy commands, ratings and update authentication are unchanged.
Artwork uses Android Canvas/Drawable primitives, has no animation loop or network
assets, and the decorative emblem is omitted on narrower screens to protect text.
Dialogs, results and secondary screens share the same palette. Existing D-pad tests
also capture the focused Home action, Settings and update confirmation dialog.

## SV Pocket 1.1.0

The main navigation is Home, Help and Settings. Home distinguishes a running bypass
from user-confirmed video playback. Help checks connectivity and the module, offers
restart, opens YouTube/SmartTube, records a user's playback confirmation, and can try
the next strategy or restore the last confirmed strategy in the same catalog.
Strategy names remain exactly as supplied by Pocket. The catalog, full tester,
manual controls and log are in Settings → Advanced settings. Back returns to the
previous screen and restores its focus; all actions support a TV remote.

The root bridge reports a fingerprint of the installed strategy files. Test sessions
persist their module version/fingerprint. Older results remain visible but are labelled
as historical when the catalog changes. They are not used as fresh recommendations.
Old 1.0.x history with no fingerprint is preserved and explicitly requires rechecking.

### Updating the installed module

Settings → Update bypass checks the signed release channel, downloads the official
sevcator ZIP, verifies its pinned SHA-256, size, module identity and ZIP structure,
and asks for confirmation. The root bridge repeats the checksum after copying to a
private directory, saves a complete pre-update module archive, then launches
`magisk --install-module` in a detached session. It does not implement its own Magisk
installer. Pocket's installer migrates its own configuration. Closing the activity
must not interrupt installation. A foreground notification covers download/install.

After Magisk stages the update, the UI offers Reboot now or Later. Reboot is never
automatic. After the next boot the bridge checks the actual installed version before
reporting completion. A failed installer is not treated as a successful update even
if it left a staging directory; the log remains available and further changes are
blocked while staged files remain. Initial module installation and Magisk/root
installation are outside this updater's scope.

Automatic *checking* runs when the app opens, at most once per 24 hours, and can be
disabled. There is no unattended installation or background polling when the app is
closed. A cached authenticated catalog (including v72 in this APK) remains available
if GitHub is unreachable. APK updates remain a separate SV Store operation.

### Publishing a reviewed module version

`updates/stable.json` is the signed channel served from this repository's
`feature/pocket-tv` branch. Only explicitly published releases are offered; the
updater never blindly installs the upstream latest release. `updates/release.json`
is the human-readable source. Before promotion, inspect upstream changes, verify
the official asset digest/size and test on the intended TV firmware/provider.

The app embeds only an RSA public key. To publish, update `release.json`, then run
`scripts/sign-module-catalog.py` with the private delivery keystore and password
file supplied via their paths, outside the repository. Signatures cover the exact
payload bytes, including version, minimum app version, URL, digest and size. The
private key/password must never be committed. Future channels can require a newer
SV Pocket build via `minAppVersionCode`. Update the bundled catalog/public key only
as appropriate when releasing a new APK; retain the public key across app updates.

### Verification scope

CI tests root-bridge lifecycle and update guards using isolated fake module/Magisk
commands; it checks the real Pocket 72 ZIP in the Android update flow while replacing
only the Magisk boundary. Instrumentation runs at 1920×1080 / 320 dpi and captures
Home, Help, history, update available and reboot pending screens. These checks do
not install Pocket on a physical Tanix and do not establish provider/video success.

## SV Pocket 1.2.6 — проверка видео

«Подбор: YouTube» сначала проверяет каталог Pocket, после чего приложение на открытом
экране автоматически пробует видимый ролик YouTube группами по пять. Для завершённой
проверки того же каталога есть «Только видеотест». Общий подбор не менялся.
Результат — 20 секунд непрерывного хода медиавремени. При нескольких успешных
кандидатах действует время до первого движения; остальные остаются в списке.
Без победителя приложение возвращает прежний выбор и состояние сервиса.
Выход из плеера приостанавливает проверку; после возврата её можно продолжить.
Неподдерживаемое встраивание или недоступный WebView не считаются оценкой стратегии.

Используется видимый стандартный YouTube IFrame Player API (открытый фильм Blender; резерв — ролик из документации YouTube),
в отдельном процессе WebView без доступа из JavaScript к Android. Исходное приложение
и SmartTube могут работать иначе. Локальный медиатест в CI воспроизводит реальный
поток в WebView тестовой сборки; отдельный запуск штатного адаптера записывает факт
воспроизведения или причину недоступности YouTube на эмуляторе.

Если сам ролик недоступен для встраивания, до первого подтверждённого результата та же стратегия повторяется с резервным роликом. Все выигравшие стратегии в сессии сравниваются на одном и том же видео.

В 1.2.7 сокращена только служебная работа. Приложение опрашивает прогресс с прежней частотой, но читает короткие поля состояния без отдельного процесса для каждого поля и не перезаписывает неизменившуюся историю, если сохранённый файл совпадает побайтно. Обновления результата, журнала и отмены сохраняются сразу. При использовании встроенного curl запрос передаётся с теми же параметрами и набором доверенных сертификатов. Сами проверки Pocket, их порядок, сетевые лимиты и 20-секундный видеотест не менялись.

## SV Pocket 1.2.9 — как выбирается стратегия по видео

Стратегии проверяются по сетевому рейтингу группами по пять, пока ролик не воспроизведут
минимум три разные стратегии. Последнюю начатую группу приложение проверяет до конца,
даже если третья успешная стратегия нашлась в её начале. Затем из **всех** стратегий,
на которых ролик шёл 20 секунд без остановок, включается та, с которой видео началось
быстрее. Если время старта совпало, сохраняется порядок сетевого рейтинга.

Если кандидаты закончились и успешных меньше трёх, приложение возвращает исходную
настройку и состояние сервиса. Прошедшие стратегии остаются в результатах для ручного
выбора. В журнале диагностики указаны результат каждой завершённой попытки и время
старта у прошедших. Это работает и для сохранённой сессии 1.2.8. Новый видеотест
можно запустить через «Подбор: YouTube» → «Только видеотест», если сохранён
завершённый сетевой подбор для текущего каталога.

## SV Pocket 1.2.10 — совместимость с Pocket v73

Приложение распознаёт штатный v73 и v73-sv1 для автоматического быстрого запуска и видеотеста. Сохраняются проверки исходного файла, сети, сессии и выбранной стратегии. Результаты v72 или другой редакции v73 не используются для автоматического выбора после смены модуля: нужен новый подбор. Правила оценки воспроизведения не менялись. Каталог обновлений для клиентов остаётся отдельным.


## SV Pocket 1.2.11 — совместимость с Pocket v74

Приложение распознаёт v74 и v74-sv1, сохраняя поддержку 71–73. Сверяет файл быстрого запуска, а для видеотеста — версию, редакцию и список стратегий. Оценка от предыдущего модуля не включит новую стратегию. Для обычного просмотра после обновления достаточно сохранённой стратегии. Каталог обновлений не меняется.

## SV Pocket 1.2.12

Для автоматического выбора теперь нужны пять разных стратегий, на каждой из которых контрольный ролик шёл 20 секунд без остановок. Приложение проверяет группы по пять до достижения порога, заканчивает начатую группу и сравнивает время старта у всех прошедших. Если кандидаты закончились раньше, сохраняется прежняя стратегия.

После обновления с 1.2.11 новый видеотест можно запустить кнопкой «Только видеотест», используя сохранённый сетевой подбор для того же каталога.

## SV Pocket 1.2.13

Когда модуль подтверждает новую стратегию, на экранах «Подбор» и «Стратегии» список прокручивается к победителю. Первая карточка показывает «Лучшая по видео · Выбрана». После этого можно листать запасные стратегии пультом.

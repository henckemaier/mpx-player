# Testes

## Como rodar

```
gradlew.bat :app:testDebugUnitTest          # todos os testes unitários (JVM + Robolectric)
gradlew.bat :app:testDebugUnitTest --tests "*RobolectricSmokeTest"
gradlew.bat :app:cleanTestDebugUnitTest :app:testDebugUnitTest   # força re-execução
```

Relatórios: `app/build/reports/tests/testDebugUnitTest/index.html`.

## Dois tipos de teste (ambos em `app/src/test`)

| Tipo | Como é escrito | Quando usar |
|---|---|---|
| **JVM puro** | classes simples + JUnit (`isReturnDefaultValues = true` devolve zeros para `android.*`) | lógica pura: parsers, `VersionCompare`, `LrcMatcher`, `PlaylistMatcher`, `ArchiveLogic`, CrashLog |
| **Robolectric** | `@RunWith(AndroidJUnit4::class)` | precisa de `Context`, `Looper`, `Bundle`/`Uri` reais, ExoPlayer, MediaSession |

Infra Robolectric (só `testImplementation`, não entra no APK): Robolectric 4.14.1, `androidx.test:core`
1.6.1, `androidx.test.ext:junit` 1.2.1, `media3-test-utils` e `media3-test-utils-robolectric` (versão = `media3`
do catálogo, 1.5.1). `testOptions.unitTests.isIncludeAndroidResources = true`. SDK simulado: 34, em
`app/src/test/resources/robolectric.properties` (o 35 exigiria Java 21 no Robolectric 4.14).

Exemplos: `playback/RobolectricSmokeTest` (ExoPlayer real com `TestExoPlayerBuilder` + `FakeClock` +
`FakeMediaSourceFactory`; fila, shuffle físico, `replaceMediaItems`, extras) e
`playback/MediaSessionRobolectricTest` (MediaSession + MediaController no mesmo processo).
Dicas: use `TestPlayerRunHelper.runUntilPlaybackState/runUntilPendingCommandsAreFullyHandled`
em vez de `Thread.sleep`; futuros do MediaController precisam de `shadowOf(Looper.getMainLooper()).idle()`.

## Primeira execução

O Robolectric baixa o `android-all-instrumented` do SDK usado (~150 MB para o 34) do Maven Central.
Cache: `~/.m2/repository/org/robolectric/android-all-instrumented/` (no Windows,
`C:\Users\<user>\.m2\...`), fora do cache do Gradle. Sem rede e sem cache, os testes Robolectric falham.
Em CI sem cache persistente o download se repete a cada job.

## Tempos (máquina de desenvolvimento, `cleanTestDebugUnitTest testDebugUnitTest`, compilação já em cache)

- Antes (267 testes JVM): 11,0 s (fria) e 7,1 s (quente)
- Depois (+9 testes Robolectric, total 276): 8,5 s, 8,3 s, 8,5 s (3 execuções quentes)
- Cada classe Robolectric custa ~2,5–3,5 s (a primeira de cada JVM paga a inicialização do sandbox).
- 1.8 marco 1 (278 testes, 7 classes Robolectric com ExoPlayer/MediaSession reais): a tarefa
  `testDebugUnitTest` leva ~22–24 s (medição do Sonar); de ponta a ponta com o Gradle,
  `cleanTestDebugUnitTest testDebugUnitTest` levou 55 s nesta máquina (14/12/2026). Os testes que
  tocam faixas falsas (FakeClock) dominam o tempo: prefira poucas voltas/faixas por teste.

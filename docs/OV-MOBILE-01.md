# OV-MOBILE-01 — Studio Preview 0.11.0

## Baseline protegido
- main f4538bd3a6320299b15eef427630fca0e8885834 / 0.10.1-background-inference.
- Mismo applicationId, namespace, firma debug histórica, ABI arm64, modelos, almacenamiento privado, SharedPreferences y servicios :inference / :asr.
- Esta entrega modifica presentación, icono, tema y versión; no cambia el motor, ASR, backend, pasos, rango de referencia, duración de salida ni descarga de modelos. No promete paridad con Windows OV-04.
- Actualizar en el POCO X7 Pro solamente con APK firmado con la misma clave, sin desinstalar. Si Android rechaza firma, detenerse.

## Interfaz
Tres destinos con navegación inferior: Estudio (texto, calidad, velocidad, consentimiento, síntesis/clonación y actividad); Mi voz (grabación, importación WAV, reproducción, transcripción editable); Ajustes (modelos, backend, duración, batería, diagnóstico). Tema oscuro nativo, acento turquesa, tarjetas, icono ORBI. Controles de 48 dp mínimo en acciones principales; uso de texto y no solo color.

## QA obligatorio antes de integrar main
1. Compilar debug con el pipeline Android existente (JDK17, SDK36, Sherpa AAR staged por CI).
2. Actualizar sobre 0.10.1 con la firma existente: verificar referencia, texto, modelo y preferencias restaurados.
3. Revisar tres pantallas, teclado, tamaños de texto, barras del sistema y navegación en POCO.
4. Grabación, importación WAV, Whisper editable, 32 pasos CPU, TTS libre y reproducción/exportación.
5. Generar en segundo plano con pantalla apagada y retomar UI. Verificar ausencia de pérdida de estado.
6. Prueba modo avión con pesos previamente descargados.

## Próximas fases
- Biblioteca vocal persistente con historial y reproductor completo.
- Importación multiformato mediante decodificador nativo y referencias largas con QA de RAM; no trasladar límites Windows sin medir.
- Comparación de calidad y perfiles de rendimiento Android; aceleración móvil no equivale a CUDA.
- Accesibilidad, contraste, manejo de errores, pruebas en dispositivos adicionales y release firmado cuando licencias lo permitan.

No se ha compilado ni instalado desde el conector. No se declara APK AAA final, ni se fusiona main antes de QA.

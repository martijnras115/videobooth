/*
  Videobooth controller - Arduino Nano ESP32
  ------------------------------------------
  Bedient een Canon EOS R50 V via de E3 afstandsbedieningsaansluiting
  (optocoupler PC817) en controleert met een lichtsensor (TEMT6000) op het
  opnamelampje (tally) of de camera echt opneemt.

  Communicatie: USB serieel, 115200 baud, één commando per regel.
  Werkt met de Serial Monitor van Arduino IDE (zet "Newline" aan) en later
  met de booth app op de tablet.

  Bedrading
    D2  -> 220 ohm -> PC817 pin 1 (anode)      PC817 pin 2 -> GND
    PC817 pin 4 -> E3 tip + ring               PC817 pin 3 -> E3 sleeve
    TEMT6000: VCC -> 3V3, GND -> GND, SIG -> A0

  Commando's (hoofdletters of kleine letters)
    HELP              lijst van commando's
    PING              antwoordt PONG
    STATUS            toont toestand, sensorwaarde en instellingen
    CAL               meet het omgevingslicht (camera mag NIET opnemen)
    RAW ON | RAW OFF  stroom van sensorwaarden, 10 per seconde
    PRESS             één druk op de knop, zonder controle
    START             start opname en wacht tot het lampje brandt
    STOP              stopt opname en wacht tot het lampje uit is
    SET PULSE <ms>    duur van een knopdruk           (standaard 250)
    SET DELTA <n>     drempel boven omgevingslicht    (standaard 300, schaal 0-4095)
    SET HOLD <ms>     hoe lang "lampje gezien" geldt  (standaard 1500, voor knipperen)
    SET STARTWAIT <ms> max wachttijd na START         (standaard 3000)
    SET STOPWAIT <ms>  max wachttijd na STOP          (standaard 4000)
    SET WATCHDOG <s>  stop opname als de host zo lang stil is, 0 = uit (standaard 0)

  Meldingen van de Arduino
    OK ...            commando ontvangen
    ERR ...           fout, met reden
    EVT RECORDING     camera neemt op (bevestigd door de sensor)
    EVT STOPPED       camera is gestopt (bevestigd door de sensor)
    EVT TALLY_ON / EVT TALLY_OFF   lampje gaat aan of uit (ook bij handmatige bediening)
    EVT UNEXPECTED_STOP           opname stopte zonder STOP (kaart vol, warmte, ...)
    EVT WATCHDOG_STOP             host was te lang stil, opname gestopt
*/

#include <Arduino.h>

// ---------- pinnen ----------
const int PIN_SHUTTER = D2;   // naar optocoupler
const int PIN_SENSOR  = A0;   // TEMT6000 SIG
const int PIN_LED     = LED_BUILTIN;

// ---------- instellingen (aan te passen met SET) ----------
uint32_t pulseMs     = 250;
int      deltaLevel  = 300;
uint32_t holdMs      = 1500;
uint32_t startWaitMs = 3000;
uint32_t stopWaitMs  = 4000;
uint32_t watchdogS   = 0;

// ---------- toestand ----------
enum State { IDLE, STARTING, RECORDING, STOPPING };
State state = IDLE;

int      baseline    = 0;
int      level       = 0;
uint32_t lastLitMs   = 0;
bool     everLit     = false;
bool     tallyOn     = false;
uint32_t stateSince  = 0;
uint32_t lastHostMs  = 0;
bool     rawStream   = false;
uint32_t lastRawMs   = 0;
uint32_t lastSampleMs = 0;

// knopdruk zonder delay()
bool     pressing    = false;
uint32_t pressStart  = 0;

String   lineBuf;

const char* stateName(State s) {
  switch (s) {
    case IDLE:      return "IDLE";
    case STARTING:  return "STARTING";
    case RECORDING: return "RECORDING";
    case STOPPING:  return "STOPPING";
  }
  return "?";
}

void setState(State s) {
  state = s;
  stateSince = millis();
}

void beginPress() {
  digitalWrite(PIN_SHUTTER, HIGH);
  pressing = true;
  pressStart = millis();
}

void updatePress() {
  if (pressing && millis() - pressStart >= pulseMs) {
    digitalWrite(PIN_SHUTTER, LOW);
    pressing = false;
  }
}

int readAverage(int samples) {
  long sum = 0;
  for (int i = 0; i < samples; i++) {
    sum += analogRead(PIN_SENSOR);
    delay(2);
  }
  return (int)(sum / samples);
}

void calibrate() {
  // ongeveer 1 seconde meten terwijl de camera niet opneemt
  baseline = readAverage(400);
  Serial.printf("OK CAL baseline=%d threshold=%d\n", baseline, baseline + deltaLevel);
}

void sampleSensor() {
  uint32_t now = millis();
  if (now - lastSampleMs < 5) return;
  lastSampleMs = now;

  level = analogRead(PIN_SENSOR);
  if (level > baseline + deltaLevel) {
    lastLitMs = now;
    everLit = true;
  }
  bool on = everLit && (now - lastLitMs < holdMs);
  if (on != tallyOn) {
    tallyOn = on;
    digitalWrite(PIN_LED, on ? HIGH : LOW);
    Serial.println(on ? "EVT TALLY_ON" : "EVT TALLY_OFF");
  }

  if (rawStream && now - lastRawMs >= 100) {
    lastRawMs = now;
    Serial.printf("RAW level=%d baseline=%d tally=%d\n", level, baseline, tallyOn ? 1 : 0);
  }
}

void updateStateMachine() {
  uint32_t now = millis();
  switch (state) {
    case IDLE:
      break;

    case STARTING:
      if (tallyOn) {
        setState(RECORDING);
        Serial.println("EVT RECORDING");
      } else if (now - stateSince > startWaitMs) {
        setState(IDLE);
        Serial.println("ERR START_TIMEOUT geen opnamelampje gezien");
      }
      break;

    case RECORDING:
      if (!tallyOn) {
        setState(IDLE);
        Serial.println("EVT UNEXPECTED_STOP");
      } else if (watchdogS > 0 && now - lastHostMs > watchdogS * 1000UL) {
        beginPress();
        setState(STOPPING);
        Serial.println("EVT WATCHDOG_STOP");
      }
      break;

    case STOPPING:
      // pas klaar als het lampje langer dan 'hold' uit is
      if (!tallyOn && !pressing) {
        setState(IDLE);
        Serial.println("EVT STOPPED");
      } else if (now - stateSince > stopWaitMs + holdMs) {
        setState(RECORDING);
        Serial.println("ERR STOP_TIMEOUT lampje brandt nog");
      }
      break;
  }
}

void printStatus() {
  Serial.printf("STATUS state=%s tally=%d level=%d baseline=%d threshold=%d "
                "pulse=%lu hold=%lu startwait=%lu stopwait=%lu watchdog=%lu\n",
                stateName(state), tallyOn ? 1 : 0, level, baseline, baseline + deltaLevel,
                (unsigned long)pulseMs, (unsigned long)holdMs,
                (unsigned long)startWaitMs, (unsigned long)stopWaitMs,
                (unsigned long)watchdogS);
}

void printHelp() {
  Serial.println("OK HELP: PING STATUS CAL RAW_ON RAW_OFF PRESS START STOP "
                 "SET_PULSE SET_DELTA SET_HOLD SET_STARTWAIT SET_STOPWAIT SET_WATCHDOG");
}

void handleSet(const String& args) {
  int sp = args.indexOf(' ');
  if (sp < 0) { Serial.println("ERR SET_NEEDS_VALUE"); return; }
  String key = args.substring(0, sp);
  long val = args.substring(sp + 1).toInt();
  if (val < 0) { Serial.println("ERR NEGATIVE"); return; }

  if      (key == "PULSE")     pulseMs = val;
  else if (key == "DELTA")     deltaLevel = val;
  else if (key == "HOLD")      holdMs = val;
  else if (key == "STARTWAIT") startWaitMs = val;
  else if (key == "STOPWAIT")  stopWaitMs = val;
  else if (key == "WATCHDOG")  watchdogS = val;
  else { Serial.println("ERR UNKNOWN_SETTING"); return; }
  Serial.printf("OK SET %s=%ld\n", key.c_str(), val);
}

void handleCommand(String cmd) {
  cmd.trim();
  cmd.toUpperCase();
  if (cmd.length() == 0) return;
  lastHostMs = millis();

  if (cmd == "PING" || cmd == "HB") {
    Serial.println("PONG");
  } else if (cmd == "HELP") {
    printHelp();
  } else if (cmd == "STATUS") {
    printStatus();
  } else if (cmd == "CAL") {
    if (tallyOn) { Serial.println("ERR CAL_WHILE_TALLY_ON stop eerst de opname"); return; }
    calibrate();
  } else if (cmd == "RAW ON") {
    rawStream = true;  Serial.println("OK RAW ON");
  } else if (cmd == "RAW OFF") {
    rawStream = false; Serial.println("OK RAW OFF");
  } else if (cmd == "PRESS") {
    if (pressing) { Serial.println("ERR BUSY"); return; }
    beginPress();
    Serial.println("OK PRESSED");
  } else if (cmd == "START") {
    if (state == RECORDING) { Serial.println("OK ALREADY_RECORDING"); Serial.println("EVT RECORDING"); return; }
    if (state != IDLE || pressing) { Serial.println("ERR BUSY"); return; }
    if (tallyOn) {
      // camera neemt al op (bijv. met de hand gestart): niet nog eens drukken
      setState(RECORDING);
      Serial.println("OK ALREADY_RECORDING");
      Serial.println("EVT RECORDING");
      return;
    }
    beginPress();
    setState(STARTING);
    Serial.println("OK STARTING");
  } else if (cmd == "STOP") {
    if (state == STARTING || state == STOPPING || pressing) { Serial.println("ERR BUSY"); return; }
    if (!tallyOn) {
      setState(IDLE);
      Serial.println("OK NOT_RECORDING");
      Serial.println("EVT STOPPED");
      return;
    }
    beginPress();
    setState(STOPPING);
    Serial.println("OK STOPPING");
  } else if (cmd.startsWith("SET ")) {
    handleSet(cmd.substring(4));
  } else {
    Serial.println("ERR UNKNOWN_COMMAND");
  }
}

void readSerial() {
  while (Serial.available()) {
    char c = (char)Serial.read();
    if (c == '\n' || c == '\r') {
      if (lineBuf.length()) handleCommand(lineBuf);
      lineBuf = "";
    } else if (lineBuf.length() < 64) {
      lineBuf += c;
    }
  }
}

void setup() {
  pinMode(PIN_SHUTTER, OUTPUT);
  digitalWrite(PIN_SHUTTER, LOW);
  pinMode(PIN_LED, OUTPUT);
  digitalWrite(PIN_LED, LOW);
  analogReadResolution(12);

  Serial.begin(115200);
  uint32_t t0 = millis();
  while (!Serial && millis() - t0 < 2000) { delay(10); }

  delay(300);
  calibrate();
  lastHostMs = millis();
  Serial.println("OK READY videobooth-controller v0.1 (typ HELP)");
}

void loop() {
  readSerial();
  updatePress();
  sampleSensor();
  updateStateMachine();
}

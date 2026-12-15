"""Audio analysis service of Music Manager: moods, tempo and genres of a song, worked out from the audio with the
Essentia models of the Music Technology Group (Universitat Pompeu Fabra, https://essentia.upf.edu/models.html).

POST /analyze?ext=m4a with the audio file as the body (any format FFmpeg reads; ext is its file extension) answers with JSON:
  version             analysis version (MODEL_VERSION); a new one makes Music Manager analyze the library again
  duration            length in seconds
  analyzed            seconds of audio the values come from (long files: a section from the middle)
  bpm                 tempo (TempoCNN)
  happy, sad, relaxed, aggressive, party, danceable, voice, acoustic, electronic
                      probabilities 0..1 of the binary classifiers (voice: sung/spoken vs. instrumental)
  approachability, engagement
                      regression values, about 0..1
  genres              [{"name": "Electronic---Drum n Bass", "score": 0.61}, ...] Discogs genre---style, best first
GET /health answers {"status": "ok", "version": ...} once the models are loaded.

One request at a time: the models use all cores the container gets, parallel requests would only wait for each other.
"""
import json
import logging
import re
import os
import sys
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

import numpy as np
from essentia.standard import (EasyLoader, MetadataReader, MonoLoader, Resample, TensorflowPredict2D,
                               TempoCNN, TensorflowPredictEffnetDiscogs)

MODEL_VERSION = "1"
MODELS = os.environ.get("ANALYZER_MODELS", "/models")
PORT = int(os.environ.get("ANALYZER_PORT", "8090"))
MAX_BODY = 1024 * 1024 * 1024
# Longer files (DJ mixes, audio books) are analyzed in a section from the middle, so memory stays bounded.
MAX_SECONDS = 15 * 60
SECTION_SECONDS = 10 * 60
RATE = 16000

log = logging.getLogger("analyzer")


def path(name):
    return os.path.join(MODELS, name)


def classes(name):
    with open(path(name), encoding="utf-8") as f:
        return json.load(f)["classes"]


class FileError(Exception):
    """The file cannot be decoded or is too short: a property of the file, answered with 422."""


class Analyzer:
    # Binary classifiers: output name -> (model, class reported as probability).
    BINARY = {
        "happy": ("mood_happy", "happy"),
        "sad": ("mood_sad", "sad"),
        "relaxed": ("mood_relaxed", "relaxed"),
        "aggressive": ("mood_aggressive", "aggressive"),
        "party": ("mood_party", "party"),
        "danceable": ("danceability", "danceable"),
        "voice": ("voice_instrumental", "voice"),
        "acoustic": ("mood_acoustic", "acoustic"),
        "electronic": ("mood_electronic", "electronic"),
    }

    def __init__(self):
        self.effnet = TensorflowPredictEffnetDiscogs(graphFilename=path("discogs-effnet-bs64-1.pb"), output="PartitionedCall:1")
        self.tempo = TempoCNN(graphFilename=path("deeptemp-k16-3.pb"))
        self.to_tempo_rate = Resample(inputSampleRate=RATE, outputSampleRate=11025, quality=4)
        self.binary = {}
        for key, (model, positive) in self.BINARY.items():
            self.binary[key] = (TensorflowPredict2D(graphFilename=path(f"{model}-discogs-effnet-1.pb"), output="model/Softmax"),
                                classes(f"{model}-discogs-effnet-1.json").index(positive))
        self.regression = {
            key: TensorflowPredict2D(graphFilename=path(f"{key}_regression-discogs-effnet-1.pb"), output="model/Identity")
            for key in ("approachability", "engagement")
        }
        self.genre = TensorflowPredict2D(graphFilename=path("genre_discogs400-discogs-effnet-1.pb"),
                                         input="serving_default_model_Placeholder", output="PartitionedCall:0")
        self.genre_classes = classes("genre_discogs400-discogs-effnet-1.json")

    def load(self, filename):
        try:
            duration = float(MetadataReader(filename=filename, failOnError=True)()[8] or 0)
        except RuntimeError:
            # TagLib does not know the format; FFmpeg may still decode it, in full.
            duration = 0.0
        if duration <= 0:
            # Length unknown: at most the first MAX_SECONDS, so memory stays bounded.
            audio = EasyLoader(filename=filename, sampleRate=RATE, startTime=0, endTime=MAX_SECONDS, replayGain=0)()
            return len(audio) / RATE, audio
        if duration > MAX_SECONDS:
            start = (duration - SECTION_SECONDS) / 2
            audio = EasyLoader(filename=filename, sampleRate=RATE, startTime=start, endTime=start + SECTION_SECONDS,
                               replayGain=0)()
        else:
            audio = MonoLoader(filename=filename, sampleRate=RATE, resampleQuality=4)()
        return duration or len(audio) / RATE, audio

    def analyze(self, filename):
        try:
            duration, audio = self.load(filename)
        except RuntimeError as e:
            # Essentia reports files it cannot read or decode as RuntimeError.
            raise FileError(str(e)) from e
        if len(audio) < RATE * 3:
            raise FileError("less than 3 seconds of audio")
        embeddings = self.effnet(audio)
        result = {"version": MODEL_VERSION, "duration": round(duration, 2), "analyzed": round(len(audio) / RATE, 2)}
        bpm, _, _ = self.tempo(self.to_tempo_rate(audio))
        result["bpm"] = round(float(bpm), 1)
        for key, (model, index) in self.binary.items():
            result[key] = round(float(np.mean(model(embeddings)[:, index])), 4)
        for key, model in self.regression.items():
            result[key] = round(float(np.mean(model(embeddings))), 4)
        scores = np.mean(self.genre(embeddings), axis=0)
        result["genres"] = [{"name": self.genre_classes[i], "score": round(float(scores[i]), 4)}
                            for i in np.argsort(scores)[::-1][:10] if scores[i] >= 0.02]
        return result


class Handler(BaseHTTPRequestHandler):
    analyzer = None
    lock = threading.Lock()

    def reply(self, status, body):
        data = json.dumps(body).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.path == "/health":
            self.reply(200, {"status": "ok", "version": MODEL_VERSION})
        else:
            self.reply(404, {"error": "not found"})

    def do_POST(self):
        if urlsplit(self.path).path != "/analyze":
            self.reply(404, {"error": "not found"})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            length = 0
        if length <= 0 or length > MAX_BODY:
            # An empty or huge file is a property of the file: 422 like an undecodable one.
            self.reply(422, {"error": "empty file" if length <= 0 else "file too large"})
            return
        # The file type comes from the extension (TagLib needs it): ?ext=m4a, letters and digits only.
        ext = parse_qs(urlsplit(self.path).query).get("ext", ["m4a"])[0].lower()
        if not re.fullmatch(r"[a-z0-9]{1,5}", ext):
            self.reply(400, {"error": "invalid ext"})
            return
        try:
            with tempfile.NamedTemporaryFile(prefix="analyze-", suffix="." + ext) as tmp:
                remaining = length
                while remaining > 0:
                    chunk = self.rfile.read(min(remaining, 1024 * 1024))
                    if not chunk:
                        break
                    tmp.write(chunk)
                    remaining -= len(chunk)
                tmp.flush()
                if remaining > 0:
                    self.reply(400, {"error": "body incomplete"})
                    return
                try:
                    with self.lock:
                        result = self.analyzer.analyze(tmp.name)
                except FileError as e:
                    log.warning("cannot analyze the file: %s", e)
                    self.reply(422, {"error": str(e)})
                    return
                except Exception as e:  # noqa: BLE001 - a failure of the service (models, memory): 500, the client tries again later
                    log.exception("analysis failed")
                    self.reply(500, {"error": str(e)})
                    return
        except OSError as e:
            # The temporary file cannot be written (disk full, /tmp not writable): the service's problem.
            log.exception("cannot store the upload")
            self.reply(500, {"error": str(e)})
            return
        self.reply(200, result)

    def log_message(self, format, *args):  # noqa: A002 - signature of BaseHTTPRequestHandler
        log.info("%s %s", self.address_string(), format % args)


def main():
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s", stream=sys.stdout)
    Handler.analyzer = Analyzer()
    log.info("models loaded (version %s), listening on port %d", MODEL_VERSION, PORT)
    # Threads, so /health answers while a song is analyzed; the analyses themselves run one after another (lock).
    ThreadingHTTPServer(("0.0.0.0", PORT), Handler).serve_forever()


if __name__ == "__main__":
    main()

/* tinyasr_cli <model.tzf> <vad.onnx> <lang> <pcm16le.raw>
 * Transcribes 16 kHz mono s16le PCM and prints one JSON array per ready piece. */
#include <stdio.h>
#include <stdlib.h>
#include "tinyasr.h"

int main(int argc, char **argv) {
    if (argc < 5) {
        fprintf(stderr, "usage: tinyasr_cli <model.tzf> <vad.onnx> <lang> <pcm16le>\n");
        return 1;
    }
    const char *asr = argv[1], *vad = argv[2], *lang = argv[3], *pcm_path = argv[4];
    FILE *fp = fopen(pcm_path, "rb");
    if (!fp) { fprintf(stderr, "cannot open audio: %s\n", pcm_path); return 1; }
    fseek(fp, 0, SEEK_END);
    long bytes = ftell(fp);
    fseek(fp, 0, SEEK_SET);
    if (bytes <= 0) { fclose(fp); fprintf(stderr, "empty audio\n"); return 1; }
    size_t samples = (size_t)(bytes / 2);
    short *raw = (short *)malloc(samples * sizeof(short));
    float *pcm = (float *)malloc(samples * sizeof(float));
    if (!raw || !pcm) { fprintf(stderr, "out of memory\n"); return 1; }
    size_t got = fread(raw, sizeof(short), samples, fp);
    fclose(fp);
    for (size_t i = 0; i < got; i++) pcm[i] = (float)raw[i] / 32768.0f;
    free(raw);

    char err[512] = {0};
    tinyasr_models *m = tinyasr_load_file(asr, vad, err, sizeof err);
    if (!m) { fprintf(stderr, "model load failed: %s\n", err); return 2; }
    tinyasr_set_threads(m, 4);
    tinyasr_file *f = tinyasr_file_new(m, lang, 0, err, sizeof err);
    if (!f) { fprintf(stderr, "session failed: %s\n", err); tinyasr_free(m); return 3; }
    tinyasr_file_push(f, pcm, got);
    tinyasr_file_finish(f);
    const char *piece;
    while ((piece = tinyasr_file_next(f)) != NULL) {
        printf("%s\n", piece);
    }
    tinyasr_file_free(f);
    tinyasr_free(m);
    free(pcm);
    return 0;
}

#include <cmath>
#include <cstdio>
#include <iostream>
#include <string>
#include "ggml/LanguageModel.h"
#include "ggml/llama.h"
static double score(LanguageModel *m, const std::string &text) {
    auto toks = m->tokenize(text);
    toks.insert(toks.begin(), 1);
    llama_context *ctx = m->context();
    llama_batch batch = m->adapter->batch;
    int n = toks.size();
    batch.n_tokens = n;
    for (int i = 0; i < n; i++) { batch.token[i]=toks[i]; batch.pos[i]=i; batch.seq_id[i][0]=0; batch.n_seq_id[i]=1; batch.logits[i]=true; }
    llama_kv_cache_seq_rm(ctx, 0, 0, -1);
    if (llama_decode(ctx, batch) != 0) { puts("decode failed"); return 0; }
    int V = llama_n_vocab(llama_get_model(ctx));
    double total = 0;
    for (int i = 0; i + 1 < n; i++) {
        float *l = llama_get_logits_ith(ctx, i);
        float mx = l[0]; for (int j=1;j<V;j++) if (l[j]>mx) mx=l[j];
        double s=0; for (int j=0;j<V;j++) s+=exp(l[j]-mx);
        total += l[toks[i+1]] - mx - log(s);
    }
    return total;
}
int main(int argc, char **argv) {
    auto *m = LlamaAdapter::createLanguageModel(argv[1]);
    if (!m) { puts("load failed"); return 1; }
    std::string line;
    while (std::getline(std::cin, line)) {
        if (line.empty()) continue;
        printf("%8.2f  %s\n", score(m, line), line.c_str());
    }
}

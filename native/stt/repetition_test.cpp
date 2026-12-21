// Pure unit check of the repetition detector. Run by tools/build-stt.sh host.
#include "repetition.h"
#include <cstdio>
#include <cstdlib>

#define CHECK(cond) do { if (!(cond)) { std::fprintf(stderr, "FAILED: %s (line %d)\n", #cond, __LINE__); std::exit(1); } } while (0)
using stt_window::hasRepeatedBlock;

int main() {
    // Looping signatures, taken from the clip evaluation logs (build/stt-eval-20261221).
    CHECK(hasRepeatedBlock("Buongiorno Buongiorno Buongiorno Buongiorno Buongiorno"));
    CHECK(hasRepeatedBlock("Accendi la luce della cucina. Accendi la luce della cucina. Accendi la luce della cucina."));
    CHECK(hasRepeatedBlock("e mi \xC3\xA8 raccolto che si sia inolio, si \xC3\xA8 inolio, si \xC3\xA8 inolio."));
    CHECK(hasRepeatedBlock("che non si trova a casa, non si trova a casa, non si trova a casa."));
    CHECK(hasRepeatedBlock("Va bene, procediamo. Va bene, procediamo."));      // 3-word block twice up to the end
    CHECK(hasRepeatedBlock("metti un timi di 10 minuti per la pasta metti un timi di 10 minuti per la pasta metti un timi"));
    CHECK(hasRepeatedBlock("Il treno per Roma parte dal binario 4 le 9-40. Il treno per Roma parte dal binario 4 le 9-40."));
    CHECK(hasRepeatedBlock("a b c a b c"));
    CHECK(hasRepeatedBlock("a b c a b c a b"));                                 // second copy cut short
    CHECK(hasRepeatedBlock("e POI, E poi, e Poi arriva"));                      // case and punctuation do not hide a repeat
    CHECK(hasRepeatedBlock("ancora \xC3\xA8 \xC3\xA8 \xC3\xA8 chiaro"));       // non-ASCII letters are word characters
    // Legitimate short repeats stay below the threshold: no needless full-window re-decode.
    CHECK(!hasRepeatedBlock("s\xC3\xAC s\xC3\xAC"));
    CHECK(!hasRepeatedBlock("no no"));
    CHECK(!hasRepeatedBlock("ciao ciao"));
    CHECK(!hasRepeatedBlock("uno due uno due"));
    CHECK(!hasRepeatedBlock("Buongiorno. Buongiorno."));
    CHECK(!hasRepeatedBlock("va bene va bene"));
    CHECK(!hasRepeatedBlock("e poi, E POI arriva"));
    CHECK(!hasRepeatedBlock("a b c a b c d e"));                                // a repeated trigram that is followed by new words
    CHECK(!hasRepeatedBlock(""));
    CHECK(!hasRepeatedBlock("Buongiorno."));
    CHECK(!hasRepeatedBlock("Quanto costa il biglietto per Milano?"));
    CHECK(!hasRepeatedBlock("La signora ha detto che il pacco sarebbe arrivato entro gioved\xC3\xAC, ma non si \xC3\xA8 visto nessuno."));
    CHECK(!hasRepeatedBlock("uno due tre quattro cinque due tre"));  // not back to back
    CHECK(!hasRepeatedBlock("l'altra cosa che mi ha detto"));       // apostrophe splits, no repeat
    std::puts("repetition_test passed");
    return 0;
}

#include <assert.h>
#include <stdbool.h>
#include <stdint.h>

typedef uint32_t u32;

#define AVC_MAX_SIDS 4

static u32 avc_spoof_sids[AVC_MAX_SIDS];
static u32 avc_spoof_priv_app_sid;

/* KERNEL_FUNCTIONS */

int main(void)
{
    u32 sid;

    avc_spoof_sids[0] = 101;
    avc_spoof_sids[1] = 202;
    avc_spoof_priv_app_sid = 999;

    assert(!avc_sid_is_ours(0));
    assert(!avc_sid_is_ours(100));
    assert(avc_sid_is_ours(101));
    assert(avc_sid_is_ours(202));

    sid = 101;
    avc_spoof_sid(&sid);
    assert(sid == 999);

    sid = 202;
    avc_spoof_sid(&sid);
    assert(sid == 999);

    sid = 100;
    avc_spoof_sid(&sid);
    assert(sid == 100);

    return 0;
}

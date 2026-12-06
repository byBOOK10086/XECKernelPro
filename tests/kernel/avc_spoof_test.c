#include <assert.h>
#include <stdbool.h>
#include <stdint.h>

typedef uint32_t u32;

#define AVC_MAX_SIDS 4

static u32 avc_spoof_sids[AVC_MAX_SIDS];
static u32 avc_spoof_proc_sid;
static u32 avc_spoof_obj_sid;

/* KERNEL_FUNCTIONS */

int main(void)
{
    u32 sid;

    avc_spoof_sids[0] = 101;
    avc_spoof_sids[1] = 202;
    avc_spoof_proc_sid = 999;
    avc_spoof_obj_sid = 777;

    assert(!avc_sid_is_ours(0));
    assert(!avc_sid_is_ours(100));
    assert(avc_sid_is_ours(101));
    assert(avc_sid_is_ours(202));

    /* 源侧：进程上下文。 */
    sid = 101;
    avc_spoof_sid(&sid, avc_spoof_proc_sid);
    assert(sid == 999);

    sid = 202;
    avc_spoof_sid(&sid, avc_spoof_proc_sid);
    assert(sid == 999);

    /* 目标侧：对象上下文，不能与源侧相同。 */
    sid = 101;
    avc_spoof_sid(&sid, avc_spoof_obj_sid);
    assert(sid == 777);

    /* 不是我们的 SID 一律不动。 */
    sid = 100;
    avc_spoof_sid(&sid, avc_spoof_proc_sid);
    assert(sid == 100);

    /* 没有解析出替换上下文时保持原值：宁可少隐藏，也不写出策略生产不出的记录。 */
    avc_spoof_obj_sid = 0;
    sid = 101;
    avc_spoof_sid(&sid, avc_spoof_obj_sid);
    assert(sid == 101);

    return 0;
}

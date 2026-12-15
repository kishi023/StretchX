package com.vstretch.app.audio

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Gaming EQ — mô hình dữ liệu theo cơ chế firmware REDMAGIC Nova (bảng "equalizer_params"):
 * mỗi game (package_name) có bộ profile riêng (eq_plan_name), mỗi profile lưu đủ 10 gain (eqgain, chuỗi "a_b_c_...").
 * Đây là profile Gaming EQ — KHÔNG liên quan tới profile âm thanh Normal/Game/Music/Movie của thiết bị, cũng không đụng AudioPrefs/Prefs.
 */
object GameEqCodec {
    /** Tương đương GameEqUtil.readEqGain(String): chuỗi 10 số nguyên phân cách "_". Sai định dạng -> trung tính (không đoán). */
    fun readEqGain(s: String?): IntArray {
        val neutral = IntArray(Eq.BANDS)
        val parts = s?.trim()?.split('_') ?: return neutral
        if (parts.size != Eq.BANDS) return neutral
        val out = IntArray(Eq.BANDS)
        for (i in 0 until Eq.BANDS) {
            val v = parts[i].trim().toIntOrNull() ?: return neutral
            out[i] = Eq.clamp(v)
        }
        return out
    }

    /** Tương đương GameEqUtil.getEqGainStr(int[]): luôn đúng 10 phần tử, kẹp -12..+12. */
    fun getEqGainStr(g: IntArray): String = Eq.normalize(g).joinToString("_")
}

class GainTemplate(val name: String, val gains: IntArray)

object GameEqDefaults {
    /** GUN_FIGHT_PKGS đã tìm thấy trong firmware. KHÔNG phải danh sách toàn bộ game được hỗ trợ. */
    val GUN_FIGHT_PKGS = setOf(
        "com.tencent.tmgp.pubgmhd", "com.tencent.mf.uam", "com.tencent.tmgp.cf",
        "com.tencent.tmgp.cod", "com.tencent.tmgp.gnyx", "com.tencent.tmgp.dfm"
    )

    const val GUN_STR = "0_4_1_1_5_2_0_0_0_0"
    const val FOOT_STR = "2_3_4_0_0_0_0_0_0_0"

    val NEUTRAL: IntArray get() = IntArray(Eq.BANDS)
    val GUN: IntArray get() = GameEqCodec.readEqGain(GUN_STR)
    val FOOT: IntArray get() = GameEqCodec.readEqGain(FOOT_STR)

    /** Các bộ gain mặc định đã xác định trong firmware — dùng làm mẫu khi tạo profile mới. */
    val TEMPLATES: List<GainTemplate> get() = listOf(
        GainTemplate("Trung tính (0 dB)", NEUTRAL),
        GainTemplate("Gun · $GUN_STR", GUN),
        GainTemplate("Foot · $FOOT_STR", FOOT),
        GainTemplate("Toàn bộ −12 dB", IntArray(Eq.BANDS) { -12 }),
        GainTemplate("Toàn bộ +12 dB", IntArray(Eq.BANDS) { 12 }),
        GainTemplate("5 băng đầu +12 / 5 băng cuối −12", IntArray(Eq.BANDS) { if (it < 5) 12 else -12 })
    )

    fun newId(): String = UUID.randomUUID().toString().take(8)

    /**
     * Dữ liệu khởi tạo cho game chưa có profile. Mọi game có "Mặc định" trung tính và đang được chọn.
     * Chỉ game trong GUN_FIGHT_PKGS có thêm "Gun" và "Foot" (đã xác định từ firmware) — không áp preset FPS cho game khác.
     */
    fun seed(pkg: String): List<EqPlan> {
        val now = System.currentTimeMillis()
        val list = ArrayList<EqPlan>()
        list.add(EqPlan(newId(), "Mặc định", NEUTRAL, NEUTRAL, now, now))
        if (pkg in GUN_FIGHT_PKGS) {
            list.add(EqPlan(newId(), "Gun", GUN, GUN, now, now))
            list.add(EqPlan(newId(), "Foot", FOOT, FOOT, now, now))
        }
        return list
    }
}

/** Một profile (tương ứng một dòng equalizer_params). [defGains] là giá trị để "Khôi phục mặc định". */
class EqPlan(
    val id: String,
    var name: String,
    var gains: IntArray,
    var defGains: IntArray,
    var useTime: Long = 0L,
    var updateTime: Long = 0L
)

class EqPkg(val pkg: String, var sel: String, val plans: MutableList<EqPlan>) {
    /** Profile đang chọn (eq_select). Luôn có ít nhất 1 profile. */
    fun current(): EqPlan {
        val p = plans.firstOrNull { it.id == sel }
        if (p != null) return p
        val f = plans.first()
        sel = f.id
        return f
    }
}

/** Lưu trữ RIÊNG trong SharedPreferences "stretchx_gameeq": mỗi package một bộ profile độc lập. */
class GameEqStore(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("stretchx_gameeq", Context.MODE_PRIVATE)
    private val pkgs = LinkedHashMap<String, EqPkg>()

    var enabled: Boolean
        get() = sp.getBoolean("enabled", true)
        set(v) { sp.edit().putBoolean("enabled", v).apply() }

    /** Game đang được chỉnh trên giao diện (có thể khác game foreground). */
    var editPkg: String
        get() = sp.getString("editPkg", "") ?: ""
        set(v) { sp.edit().putString("editPkg", v).apply() }

    init { load() }

    fun has(pkg: String): Boolean = pkgs.containsKey(pkg)
    fun get(pkg: String): EqPkg? = pkgs[pkg]
    fun packages(): List<String> = pkgs.keys.toList()

    /** Game chưa có profile -> tạo dữ liệu mặc định hợp lý. Không bao giờ dùng lại gain của game khác. */
    fun ensure(pkg: String): EqPkg {
        pkgs[pkg]?.let { return it }
        val plans = GameEqDefaults.seed(pkg).toMutableList()
        val e = EqPkg(pkg, plans.first().id, plans)
        pkgs[pkg] = e
        save()
        return e
    }

    private fun nameTaken(e: EqPkg, name: String, exceptId: String? = null): Boolean =
        e.plans.any { it.id != exceptId && it.name.equals(name, ignoreCase = true) }

    /** Điều kiện duy nhất của firmware là (eq_plan_name, package_name) -> tên không được trùng trong cùng game. */
    fun uniqueName(pkg: String, base: String): String {
        val e = ensure(pkg)
        val b = base.trim().take(20).ifBlank { "Profile" }
        if (!nameTaken(e, b)) return b
        var n = 2
        while (nameTaken(e, "$b $n")) n++
        return "$b $n"
    }

    fun createPlan(pkg: String, name: String, gains: IntArray): EqPlan {
        val e = ensure(pkg)
        val now = System.currentTimeMillis()
        val g = Eq.normalize(gains.copyOf())
        val p = EqPlan(GameEqDefaults.newId(), uniqueName(pkg, name), g, g.copyOf(), now, now)
        e.plans.add(p)
        e.sel = p.id
        save()
        return p
    }

    /** @return false nếu tên rỗng hoặc trùng profile khác của cùng game. */
    fun rename(pkg: String, id: String, name: String): Boolean {
        val e = pkgs[pkg] ?: return false
        val n = name.trim().take(20)
        if (n.isEmpty() || nameTaken(e, n, id)) return false
        val p = e.plans.firstOrNull { it.id == id } ?: return false
        p.name = n; p.updateTime = System.currentTimeMillis()
        save()
        return true
    }

    fun select(pkg: String, id: String) {
        val e = pkgs[pkg] ?: return
        val p = e.plans.firstOrNull { it.id == id } ?: return
        e.sel = id
        p.useTime = System.currentTimeMillis()
        save()
    }

    /** Lưu đủ 10 băng của profile (không chỉ băng vừa đổi). */
    fun setGains(pkg: String, id: String, gains: IntArray) {
        val p = pkgs[pkg]?.plans?.firstOrNull { it.id == id } ?: return
        p.gains = Eq.normalize(gains.copyOf())
        p.updateTime = System.currentTimeMillis()
        save()
    }

    fun resetPlan(pkg: String, id: String): IntArray? {
        val p = pkgs[pkg]?.plans?.firstOrNull { it.id == id } ?: return null
        p.gains = p.defGains.copyOf()
        p.updateTime = System.currentTimeMillis()
        save()
        return p.gains.copyOf()
    }

    /** Không cho xóa profile cuối cùng. */
    fun deletePlan(pkg: String, id: String): Boolean {
        val e = pkgs[pkg] ?: return false
        if (e.plans.size <= 1) return false
        if (!e.plans.removeAll { it.id == id }) return false
        if (e.sel == id) e.sel = e.plans.first().id
        save()
        return true
    }

    // ---------------------------------------------------------------- persistence

    private fun load() {
        val raw = sp.getString("data", "") ?: ""
        if (raw.isBlank()) return
        try {
            val o = JSONObject(raw)
            val keys = o.keys()
            while (keys.hasNext()) {
                val pkg = keys.next()
                val po = o.getJSONObject(pkg)
                val arr = po.getJSONArray("plans")
                val plans = ArrayList<EqPlan>()
                for (i in 0 until arr.length()) {
                    val r = arr.getJSONObject(i)
                    val gains = GameEqCodec.readEqGain(r.optString("eqgain", ""))
                    plans.add(EqPlan(
                        r.optString("unique_id").ifBlank { GameEqDefaults.newId() },
                        r.optString("eq_plan_name").ifBlank { "Profile" },
                        gains,
                        GameEqCodec.readEqGain(r.optString("default_gain", GameEqCodec.getEqGainStr(gains))),
                        r.optLong("eq_use_time", 0L), r.optLong("plan_update_time", 0L)
                    ))
                }
                if (plans.isNotEmpty()) pkgs[pkg] = EqPkg(pkg, po.optString("eq_select"), plans)
            }
        } catch (_: Exception) { pkgs.clear() }
    }

    private fun save() {
        val o = JSONObject()
        pkgs.values.forEach { e ->
            val arr = JSONArray()
            e.plans.forEach { p ->
                arr.put(JSONObject()
                    .put("unique_id", p.id)
                    .put("eq_plan_name", p.name)
                    .put("eqgain", GameEqCodec.getEqGainStr(p.gains))
                    .put("default_gain", GameEqCodec.getEqGainStr(p.defGains))
                    .put("eq_use_time", p.useTime)
                    .put("plan_update_time", p.updateTime))
            }
            o.put(e.pkg, JSONObject().put("eq_select", e.sel).put("plans", arr))
        }
        sp.edit().putString("data", o.toString()).apply()
    }
}

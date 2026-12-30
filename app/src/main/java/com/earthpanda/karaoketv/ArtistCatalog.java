package com.earthpanda.karaoketv;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class ArtistCatalog {
    private ArtistCatalog() {}

    // 名称、全拼、首字母。资源编号与顺序一致，新条目追加到末尾。
    private static final String[][] ARTISTS = {
            {"周杰伦", "zhoujielun", "zjl"},
            {"陈奕迅", "chenyixun", "cyx"},
            {"林俊杰", "linjunjie", "ljj"},
            {"薛之谦", "xuezhiqian", "xzq"},
            {"邓紫棋", "dengziqi", "dzq"},
            {"梁静茹", "liangjingru", "ljr"},
            {"刘若英", "liuruoying", "lry"},
            {"周华健", "zhouhuajian", "zhj"},
            {"王菲", "wangfei", "wf"},
            {"张学友", "zhangxueyou", "zxy"},
            {"刘德华", "liudehua", "ldh"},
            {"张惠妹", "zhanghuimei", "zhm"},
            {"张韶涵", "zhangshaohan", "zsh"},
            {"周传雄", "zhouchuanxiong", "zcx"},
            {"五月天", "wuyuetian", "wyt"},
            {"李荣浩", "lironghao", "lrh"},
            {"周深", "zhoushen", "zs"},
            {"张杰", "zhangjie", "zj"},
            {"蔡依林", "caiyilin", "cyl"},
            {"韩红", "hanhong", "hh"},
            {"李宇春", "liyuchun", "lyc"},
            {"谭维维", "tanweiwei", "tww"},
            {"汪苏泷", "wangsulong", "wsl"},
            {"陈楚生", "chenchusheng", "ccs"},
            {"王栎鑫", "wangyuexin", "wyx"},
            {"阿云嘎", "ayunga", "ayg"},
            {"李克勤", "likeqin", "lkq"},
            {"白举纲", "baijugang", "bjg"},
            {"胡夏", "huxia", "hx"},
            {"任贤齐", "renxianqi", "rxq"},
            {"郁可唯", "yukewei", "ykw"},
            {"萧敬腾", "xiaojingteng", "xjt"},
            {"莫文蔚", "mowenwei", "mww"},
            {"杨宗纬", "yangzongwei", "yzw"},
            {"容祖儿", "rongzuer", "rze"},
            {"张艺兴", "zhangyixing", "zyx"},
            {"苏有朋", "suyoupeng", "syp"},
            {"陈伟霆", "chenweiting", "cwt"},
            {"易烊千玺", "yiyangqianxi", "yyqx"},
            {"蔡程昱", "caichengyu", "ccy"},
            {"王晰", "wangxi", "wx"},
            {"王源", "wangyuan", "wy"},
            {"张靓颖", "zhangliangying", "zly"},
            {"王一博", "wangyibo", "wyb"},
            {"王嘉尔", "wangjiaer", "wje"},
            {"那英", "naying", "ny"},
            {"炎明熹", "yanmingxi", "ymx"},
            {"刘涛", "liutao", "lt"},
            {"刘宇宁", "liuyuning", "lyn"},
            {"李健", "lijian", "lj"},
            {"谭咏麟", "tanyonglin", "tyl"},
            {"钟镇涛", "zhongzhentao", "zzt"},
            {"李谷一", "liguyi", "lgy"},
            {"李玉刚", "liyugang", "lyg"},
            {"魏晨", "weichen", "wc"},
            {"郑棋元", "zhengqiyuan", "zqy"},
            {"毛不易", "maobuyi", "mby"},
            {"刘媛媛", "liuyuanyuan", "lyy"},
            {"黄霄雲", "huangxiaoyun", "hxy"},
            {"凤凰传奇", "fenghuangchuanqi", "fhcq"},
            {"王铮亮", "wangzhengliang", "wzl"},
            {"张远", "zhangyuan", "zy"},
            {"陆虎", "luhu", "lh"},
            {"吉克隽逸", "jikejunyi", "jkjy"},
            {"尚雯婕", "shangwenjie", "swj"},
            {"许嵩", "xusong", "xs"},
            {"孙楠", "sunnan", "sn"},
            {"黄绮珊", "huangqishan", "hqs"},
            {"海来阿木", "hailaiamu", "hlam"},
            {"周笔畅", "zhoubichang", "zbc"},
            {"吴克群", "wukequn", "wkq"},
            {"张含韵", "zhanghanyun", "zhy"},
            {"黄龄", "huangling", "hl"},
            {"萨顶顶", "sadingding", "sdd"},
            {"张英席", "zhangyingxi", "zyx"},
            {"雷佳", "leijia", "lj"},
            {"汤非", "tangfei", "tf"},
            {"杨坤", "yangkun", "yk"},
            {"韩磊", "hanlei", "hl"},
            {"张信哲", "zhangxinzhe", "zxz"},
            {"林依轮", "linyilun", "lyl"},
            {"蔡国庆", "caiguoqing", "cgq"},
            {"檀健次", "tanjianci", "tjc"},
            {"戴荃", "daiquan", "dq"},
            {"陈丽君", "chenlijun", "clj"},
            {"艾热", "aire", "ar"},
            {"张淇", "zhangqi", "zq"},
            {"唐汉霄", "tanghanxiao", "thx"},
            {"沙宝亮", "shabaoliang", "sbl"},
            {"徐千雅", "xuqianya", "xqy"},
            {"玖月奇迹", "jiuyueqiji", "jyqj"},
            {"刘欢", "liuhuan", "lh"},
            {"张也", "zhangye", "zy"},
            {"吕继宏", "lvjihong", "ljh"},
            {"韦唯", "weiwei", "ww"},
            {"杨洪基", "yanghongji", "yhj"},
            {"孙悦", "sunyue", "sy"},
            {"黛青塔娜", "daiqingtana", "dqtn"},
            {"吴彤", "wutong", "wt"},
            {"张尕怂", "zhanggasong", "zgs"},
            {"曹轩宾", "caoxuanbin", "cxb"},
            {"崔开潮", "cuikaichao", "ckc"},
            {"王赫野", "wangheye", "why"},
            {"陈彼得", "chenbide", "cbd"},
            {"扎西顿珠", "zhaxidunzhu", "zxdz"},
            {"师鹏", "shipeng", "sp"},
            {"金志文", "jinzhiwen", "jzw"},
            {"谭晶", "tanjing", "tj"},
            {"严当当", "yandangdang", "ydd"},
            {"褚海辰", "chuhaichen", "chc"},
            {"伊丽媛", "yiliyuan", "yly"},
            {"费翔", "feixiang", "fx"},
            {"张明敏", "zhangmingmin", "zmm"},
            {"蒋大为", "jiangdawei", "jdw"},
            {"腾格尔", "tenggeer", "tge"},
            {"刀郎", "daolang", "dl"},
            {"乌兰图雅", "wulantuya", "wlty"},
            {"祖海", "zuhai", "zh"},
            {"龚琳娜", "gonglinna", "gln"},
            {"刘和刚", "liuhegang", "lhg"},
            {"关牧村", "guanmucun", "gmc"},
            {"黄子弘凡", "huangzihongfan", "hzhf"},
            {"刘惜君", "liuxijun", "lxj"},
            {"陈小春", "chenxiaochun", "cxc"},
            {"郭富城", "guofucheng", "gfc"},
            {"王心凌", "wangxinling", "wxl"},
            {"张碧晨", "zhangbichen", "zbc"},
            {"光良", "guangliang", "gl"},
            {"品冠", "pinguan", "pg"},
            {"赵传", "zhaochuan", "zc"},
            {"韩庚", "hangeng", "hg"},
            {"张栋梁", "zhangdongliang", "zdl"},
            {"徐佳莹", "xujiaying", "xjy"},
            {"常石磊", "changshilei", "csl"},
            {"金海心", "jinhaixin", "jhx"}
    };
    static final String[] NAMES = new String[ARTISTS.length];
    static {
        for (int i = 0; i < ARTISTS.length; i++) NAMES[i] = ARTISTS[i][0];
    }

    private static String normalize(String value) {
        StringBuilder result = new StringBuilder();
        String variants = "倫陳謙鄧靜劉華張學傳榮傑韓紅譚維蘇瀧櫟雲舉綱賢齊鬱蕭騰楊緯兒藝興偉璽靚穎爾濤寧詠鍾鎮剛鄭單純黃鳳錚遠陸雋許孫綺來筆暢吳羣韻齡薩頂湯輪國慶麗熱漢寶蹟歡呂繼韋悅慫軒賓開頓師鵬嚴噹臺裏鐘週費蔣為烏蘭圖龔關趙棟瑩";
        String simple   = "伦陈谦邓静刘华张学传荣杰韩红谭维苏泷栎云举纲贤齐郁萧腾杨纬儿艺兴伟玺靓颖尔涛宁咏钟镇刚郑单纯黄凤铮远陆隽许孙绮来笔畅吴群韵龄萨顶汤轮国庆丽热汉宝迹欢吕继韦悦怂轩宾开顿师鹏严当台里钟周费蒋为乌兰图龚关赵栋莹";
        for (char c : value.toLowerCase(Locale.ROOT).toCharArray()) {
            if (Character.isWhitespace(c) || c == '.' || c == '-') continue;
            int index = variants.indexOf(c);
            result.append(index < 0 ? c : simple.charAt(index));
        }
        return result.toString().replace("ü", "v");
    }

    static List<Integer> browse(String query) {
        if (!query.isEmpty()) return search(query);
        List<Integer> results = new ArrayList<>(NAMES.length);
        for (int i = 0; i < NAMES.length; i++) results.add(i);
        return results;
    }

    static boolean contains(String name) {
        for (String artist : NAMES) if (artist.equals(name)) return true;
        return false;
    }

    static List<Integer> search(String value) {
        List<Integer> results = new ArrayList<>();
        if (value == null) return results;
        String query = normalize(value);
        if (query.isEmpty()) return results;
        for (int i = 0; i < ARTISTS.length; i++) {
            String[] artist = ARTISTS[i];
            if (artist[0].replace('雲', '云').contains(query) || artist[1].contains(query)
                    || artist[2].startsWith(query)
                    || ("邓紫棋".equals(artist[0]) && ("gem".equals(query) || "gem邓紫棋".equals(query)))) {
                results.add(i);
            }
        }
        return results;
    }
}

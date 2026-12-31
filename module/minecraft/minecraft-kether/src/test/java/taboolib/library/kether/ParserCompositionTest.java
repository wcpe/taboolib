package taboolib.library.kether;

import com.mojang.datafixers.Products;
import com.mojang.datafixers.kinds.App;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 使用固定值解析器，单独验证组合顺序和返回值。 */
class ParserCompositionTest {

    @Test
    void 旧宿主不需要从接口继承组合方法() throws NoSuchMethodException {
        assertEquals(Products.P1.class, Parser.Instance.class.getDeclaredMethod("group", App.class).getReturnType());
        assertEquals(Products.P2.class, Parser.Instance.class.getDeclaredMethod("group", App.class, App.class).getReturnType());
    }

    @Test
    void 保持一元和二元组合的调用约定() {
        Parser.Instance instance = Parser.instance();
        Parser<Integer> single = (Parser<Integer>) instance.group(Parser.point(3))
                .apply(instance, n -> n + 4);
        Parser<Integer> pair = (Parser<Integer>) instance.group(Parser.point(2), Parser.point(3))
                .apply(instance, (a, b) -> a * 10 + b);
        assertEquals(7, evaluate(single));
        assertEquals(23, evaluate(pair));
    }

    @Test
    void 多个参数按原顺序合并() {
        Parser<Integer> first = Parser.point(2);
        Parser<Integer> second = Parser.point(3);
        assertEquals(23, evaluate(first.fold(second, (a, b) -> a * 10 + b)));
        assertEquals(234, evaluate(first.fold(second, Parser.point(4), (a, b, c) -> a * 100 + b * 10 + c)));
    }

    private int evaluate(Parser<Integer> parser) {
        return parser.reader.apply(null).run(null).join();
    }
}

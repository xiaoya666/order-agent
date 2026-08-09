package com.example.demo;

import com.example.demo.cli.Main;

/**
 * 应用启动类（IDE / 打包运行的入口）。本项目是纯 CLI，没有 Spring 容器，
 * 这里只是把命令行参数原样转交给分诊 CLI：
 * <ul>
 *   <li>无参数 → 默认跑 {@code queue}（逐单打印审计记录）；</li>
 *   <li>{@code queue [dir]} / {@code eval [dir]} → 见 {@link Main}。</li>
 * </ul>
 * 在 IDE 里直接点运行即可；命令行推荐用 {@code ./run.sh}。
 */
public final class DemoApplication {

    private DemoApplication() {
    }

    public static void main(String[] args) throws Exception {
        Main.main(args);
    }
}

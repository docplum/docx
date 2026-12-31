/**
 * 在本地读取未加密的 DOCX，输出 PDF。入口为 {@link org.docplum.docx.DocxDocument}。
 * <pre>{@code
 * var doc = DocxDocument.open("input.docx").withLayoutFonts(Path.of("fonts"));
 * var pdf = doc.writePdf("out/document.pdf");
 * pdf.warnings().forEach(System.err::println);
 * }</pre>
 * <p>配置方法返回新的文档视图。输入与输出也可使用流，由调用方关闭。
 * 若需要尽量复现相同的分页，请固定字体、JDK 和可选的文字处理库。
 * {@link org.docplum.docx.FallbackLayout} 提供文档未给出版式时的默认值。
 */
package org.docplum.docx;

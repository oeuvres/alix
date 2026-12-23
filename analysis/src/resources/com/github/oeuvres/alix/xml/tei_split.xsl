<?xml version="1.0" encoding="UTF-8"?>
<!-- Shared source partition for split TEI publications. XPath/XSLT 1.0. -->
<xsl:stylesheet version="1.0"
  xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
  xmlns:tei="http://www.tei-c.org/ns/1.0"
  exclude-result-prefixes="tei">

  <!-- Only structural paths from the main text are eligible, not divisions
       embedded in notes, quotations, metadata, etc. -->
  <xsl:variable name="split-names"
    select="' text group body front back div div0 div1 div2 div3 div4 div5 div6 div7 '"/>
  <xsl:variable name="split-sections" select="/tei:TEI/tei:text/descendant-or-self::*[
    not(ancestor-or-self::*[ancestor-or-self::tei:text][
      not(self::tei:* and contains($split-names, concat(' ', local-name(), ' ')))
    ])
  ]"/>

  <!-- Declared split points, not necessarily independently generated pages. -->
  <xsl:key name="split-candidate" match="
    tei:*[starts-with(local-name(), 'div')][normalize-space(.) != ''][
      contains(@type, 'article')
      or contains(@type, 'chapter')
      or contains(@subtype, 'split')
      or contains(@type, 'act')
      or contains(@type, 'poem')
      or contains(@type, 'letter')
    ]
    | tei:group/tei:text
    " use="generate-id()"/>

  <xsl:variable name="split-candidates"
    select="$split-sections[key('split-candidate', generate-id())]"/>

  <!-- Explicit document type wins; otherwise the presence of candidates
       distinguishes a book from a single-page article. -->
  <xsl:variable name="split-book" select="
    /*/@type = 'book'
    or (not(/*/@type = 'article' or /*/@type = 'document') and boolean($split-candidates))
  "/>

  <xsl:variable name="split-ancestors" select="$split-candidates/ancestor::*"/>
  <xsl:variable name="split-branches" select="
    $split-sections[count(. | $split-ancestors) = count($split-ancestors)]
  "/>

  <!-- All first structural children of the branches. Each preamble ends
       immediately before its own first structural child. -->
  <xsl:variable name="split-boundaries" select="
    $split-branches/*[count(. | $split-sections) = count($split-sections)][1]
  "/>

  <xsl:variable name="split-preambles" select="
    $split-boundaries/preceding-sibling::tei:*[
      not(self::tei:head or self::tei:pb or self::tei:index or self::tei:note[@type = 'bibl'])
      and (normalize-space(.) != '' or self::tei:graphic or descendant::tei:graphic)
    ]/parent::*
  "/>

  <!-- The maximal terminal sections, including unmarked siblings. -->
  <xsl:variable name="split-leaves" select="
    $split-sections[count(. | $split-branches) != count($split-branches)]
      [parent::*[count(. | $split-branches) = count($split-branches)]]
      [normalize-space(.) != '' or descendant::tei:graphic]
  "/>

  <!-- A book without declared chapters has one text document.
       Both consumers iterate this exact node-set in source order. -->
  <xsl:variable name="split" select="
    ($split-preambles | $split-leaves | /tei:TEI/tei:text[not($split-candidates)])[$split-book]
  "/>

  <!-- Both standalone-article consumers render the body. -->
  <xsl:variable name="single-content" select="/tei:TEI/tei:text/tei:body"/>

  <!-- Do not silently hide content between or after split sections. This
       diagnostic does not change the historical partition. -->
  <xsl:template name="split-check">
    <xsl:if test="$split-book">
      <xsl:for-each select="$split-branches">
        <xsl:variable name="first" select="*[count(. | $split-boundaries) = count($split-boundaries)]"/>
        <xsl:if test="$first/following-sibling::tei:*[
          count(. | $split-sections) != count($split-sections)
          and not(self::tei:pb or self::tei:index or self::tei:note[@type = 'bibl'])
          and (normalize-space(.) != '' or self::tei:graphic or descendant::tei:graphic)
        ]">
          <xsl:message>Unassigned content after a split boundary: <xsl:call-template name="idpath"/></xsl:message>
        </xsl:if>
      </xsl:for-each>
    </xsl:if>
  </xsl:template>
</xsl:stylesheet>

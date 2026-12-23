<?xml version="1.0" encoding="UTF-8"?>
<!--
TEI to HTML, handling notes and editorial interventions

Part of Teinte https://github.com/oeuvres/teinte
BSD-3-Clause https://opensource.org/licenses/BSD-3-Clause
© 2016 Frederic.Glorieux@fictif.org 


-->
<xsl:transform version="1.0"
  exclude-result-prefixes="tei exslt"
  extension-element-prefixes="exslt"
  xmlns="http://www.w3.org/1999/xhtml"
  xmlns:exslt="http://exslt.org/common"
  xmlns:tei="http://www.tei-c.org/ns/1.0"
  xmlns:xsl="http://www.w3.org/1999/XSL/Transform">
  <!-- Shared templates -->
  <xsl:import href="../tei_common.xsl"/>


  <!-- ========================================================
       01. Footnote collection
       Collect notes in reading order, then group by their rendered class.
       ======================================================== -->
  <!-- Render the notes of the selected document or section once, in stable class order. -->
  <xsl:template name="footnotes">
    <xsl:param name="tei" select="."/>
    <xsl:variable name="notes">
      <xsl:apply-templates select="$tei" mode="fn"/>
    </xsl:variable>
    <xsl:if test="exslt:node-set($notes)/*">
      <section class="footnotes">
        <xsl:for-each select="exslt:node-set($notes)/*">
          <xsl:sort select="substring-before(concat(@class, ' '), ' ')"/>
          <xsl:value-of select="$lf"/>
          <xsl:copy-of select="."/>
        </xsl:for-each>
      </section>
    </xsl:if>
  </xsl:template>

  <!-- Do not copy running text during footnote collection. -->
  <xsl:template match="text()" mode="fn"/>

  <!-- Traverse source elements to find inline notes. -->
  <xsl:template match="*" mode="fn">
    <xsl:apply-templates mode="fn"/>
  </xsl:template>

  <!-- Collect footnotes; block and marginal notes are already rendered in place. -->
  <xsl:template match="tei:note" mode="fn" name="fn">
    <xsl:choose>
      <xsl:when test="
        @place = 'margin'
        or parent::tei:back
        or parent::tei:div
        or parent::tei:div0
        or parent::tei:div1
        or parent::tei:div2
        or parent::tei:div3
        or parent::tei:div4
        or parent::tei:front
        or parent::tei:notesStmt
        or parent::tei:sp
      ">
        <xsl:apply-templates mode="fn"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:call-template name="note"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>


  <!-- ========================================================
       02. Note numbering and links
       Keep printed numbers, chapter-local sequences and separate editor numbering.
       ======================================================== -->
  <!-- Number actual notes by explicit n, responsibility and rendering format. -->
  <xsl:template match="tei:note" mode="n">
    <xsl:variable name="resp" select="@resp"/>
    <xsl:variable name="format" select="substring-before(concat(normalize-space(@rend), ' '), ' ')"/>
    <xsl:variable name="chapter" select="boolean($split and ancestor::*[@type = 'chapter'])"/>
    <xsl:choose>
      <xsl:when test="@n">
        <xsl:value-of select="@n"/>
      </xsl:when>
      <!-- Block notes are numbered within their structural container. -->
      <xsl:when test="
        parent::tei:back
        or parent::tei:div
        or parent::tei:div0
        or parent::tei:div1
        or parent::tei:div2
        or parent::tei:div3
        or parent::tei:div4
        or parent::tei:front
        or parent::tei:notesStmt
        or parent::tei:sp
      ">
        <xsl:choose>
          <xsl:when test="not($split)">
            <xsl:number count="tei:note[parent::tei:div]"/>
          </xsl:when>
          <xsl:when test="$chapter">
            <xsl:number count="tei:note[parent::tei:div]" from="tei:*[@type = 'chapter']"/>
          </xsl:when>
          <xsl:otherwise>
            <xsl:number count="tei:note[parent::tei:div]" from="tei:div"/>
          </xsl:otherwise>
        </xsl:choose>
      </xsl:when>
      <!-- A chapter restarts the sequence only in split output. -->
      <xsl:when test="$format != '' and translate($format, '1AaIi', '') = ''">
        <xsl:number level="any" format="{$format}"
          count="tei:note[substring-before(concat(normalize-space(@rend), ' '), ' ') = $format]"
          from="tei:text[not($chapter)] | tei:*[@type = 'chapter'][$chapter]"/>
      </xsl:when>
      <!-- Preserve Roman numbering of explicitly encoded apparatus notes. -->
      <xsl:when test="@type = 'app'">
        <xsl:number level="any" format="I" count="tei:note[@type = 'app']"
          from="tei:text[not($chapter)] | tei:*[@type = 'chapter'][$chapter]"/>
      </xsl:when>
      <xsl:when test="@resp = 'editor'">
        <xsl:number level="any" format="a" count="tei:note[@resp = $resp]"
          from="tei:text[not($chapter)] | tei:*[@type = 'chapter'][$chapter]"/>
      </xsl:when>
      <xsl:when test="@resp">
        <xsl:number level="any" count="tei:note[@resp = $resp]"
          from="tei:text[not($chapter)] | tei:*[@type = 'chapter'][$chapter]"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:number level="any" count="tei:note[
          not(@resp)
          and not(@rend)
          and not(@place = 'margin')
          and not(parent::tei:div)
          and not(parent::tei:notesStmt)
        ]" from="tei:text[not($chapter)] | tei:*[@type = 'chapter'][$chapter]"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Optional path to a separate notes page. -->
  <xsl:template name="notepage">
    <xsl:value-of select="$fnpage"/>
  </xsl:template>

  <!-- Render an explicit note reference. -->
  <xsl:template match="tei:ref[@type='note']">
    <xsl:call-template name="noteref"/>
  </xsl:template>

  <!-- Render a note reference; its number is not part of the searchable text. -->
  <xsl:template name="noteref">
    <xsl:param name="class">noteref</xsl:param>
    <xsl:variable name="n">
      <xsl:apply-templates select="." mode="n"/>
    </xsl:variable>
    <xsl:variable name="id">
      <xsl:text>fnref</xsl:text>
      <xsl:value-of select="$n"/>
    </xsl:variable>
    <xsl:variable name="last" select="preceding-sibling::node()[1]"/>
    <xsl:variable name="lastchar" select="substring($last, string-length($last))"/>
    <xsl:choose>
      <xsl:when test="parent::tei:seg[contains(@rendition, '#interval')]">
        <a id="{$id}_">‌</a>
      </xsl:when>
      <xsl:otherwise>
        <xsl:variable name="target">
          <xsl:choose>
            <xsl:when test="@target">
              <xsl:value-of select="substring-before(concat(@target, ' '), ' ')"/>
            </xsl:when>
            <xsl:otherwise>
              <xsl:call-template name="notepage"/>
              <xsl:text>#fn</xsl:text>
              <xsl:value-of select="$n"/>
            </xsl:otherwise>
          </xsl:choose>
        </xsl:variable>
        <xsl:if test="translate($lastchar, '  &#9;&#10;&#13;', '') != ''"> </xsl:if>
        <a class="{$class}" role="doc-noteref" href="{$target}" id="{$id}" data-noindex="">
          <xsl:value-of select="$n"/>
        </a>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Link from the note back to its reference; exclude the link number from indexing. -->
  <xsl:template name="noteback">
    <xsl:param name="class">noteback</xsl:param>
    <xsl:variable name="n">
      <xsl:apply-templates select="." mode="n"/>
    </xsl:variable>
    <a class="{$class}" role="doc-backlink" data-noindex="">
      <xsl:attribute name="href">
        <xsl:choose>
          <xsl:when test="@target">
            <xsl:value-of select="substring-before(concat(@target, ' '), ' ')"/>
          </xsl:when>
          <xsl:otherwise>
            <xsl:call-template name="notepage"/>
            <xsl:text>#fnref</xsl:text>
            <xsl:value-of select="$n"/>
          </xsl:otherwise>
        </xsl:choose>
      </xsl:attribute>
      <xsl:value-of select="$n"/>
    </a>
    <xsl:value-of select="$lf"/>
  </xsl:template>


  <!-- ========================================================
       03. Note rendering
       Inline references, marginal notes and separate note blocks.
       ======================================================== -->
  <!-- Render marginal notes in place and ordinary footnotes as references. -->
  <xsl:template match="tei:note | tei:*[@rend='note']">
    <xsl:choose>
      <xsl:when test="@place = 'margin'">
        <xsl:call-template name="note"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:call-template name="noteref"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Render note content, flattening a single paragraph or quotation. -->
  <xsl:template name="note">
    <xsl:variable name="id">
      <xsl:choose>
        <xsl:when test="@place = 'margin' and @xml:id">
          <xsl:value-of select="@xml:id"/>
        </xsl:when>
        <xsl:when test="@place = 'margin'">
          <xsl:text>margin</xsl:text>
          <xsl:number level="any" count="tei:note[@place = 'margin']"/>
        </xsl:when>
        <xsl:otherwise>
          <xsl:text>fn</xsl:text>
          <xsl:apply-templates select="." mode="n"/>
        </xsl:otherwise>
      </xsl:choose>
    </xsl:variable>
    <xsl:variable name="text">
      <xsl:for-each select="text()">
        <xsl:value-of select="normalize-space(.)"/>
      </xsl:for-each>
    </xsl:variable>
    <aside role="doc-footnote">
      <xsl:call-template name="atts">
        <xsl:with-param name="class">
          <xsl:choose>
            <xsl:when test="@resp='author'">1</xsl:when>
            <xsl:when test="@resp='editor'">a</xsl:when>
          </xsl:choose>
        </xsl:with-param>
        <xsl:with-param name="id">
          <xsl:value-of select="$id"/>
        </xsl:with-param>
      </xsl:call-template>
      <xsl:variable name="noteback">
        <xsl:if test="not(@place = 'margin')">
          <xsl:call-template name="noteback"/>
        </xsl:if>
      </xsl:variable>
      <xsl:choose>
        <xsl:when test="$text='' and count(*)=1 and (tei:p or tei:quote)">
          <xsl:copy-of select="$noteback"/>
          <xsl:apply-templates select="*/node()"/>
        </xsl:when>
        <xsl:when test="@place = 'margin' and $text=''">
          <xsl:for-each select="*">
            <xsl:apply-templates/>
            <xsl:if test="position()!=last()">
              <br/>
            </xsl:if>
          </xsl:for-each>
        </xsl:when>
        <xsl:when test="$text='' and *[1][self::tei:p]">
          <p class="noindent">
            <xsl:copy-of select="$noteback"/>
            <xsl:apply-templates select="*[1]/node()"/>
          </p>
          <xsl:apply-templates select="*[position() &gt; 1]"/>
        </xsl:when>
        <xsl:otherwise>
          <xsl:copy-of select="$noteback"/>
          <xsl:apply-templates/>
        </xsl:otherwise>
      </xsl:choose>
    </aside>
  </xsl:template>

  <!-- Render a source division containing notes. -->
  <xsl:template match="tei:div[@type='notes' or @type='footnotes']">
    <section class="footnotes">
      <xsl:attribute name="id">
        <xsl:call-template name="id"/>
      </xsl:attribute>
      <xsl:apply-templates/>
    </section>
  </xsl:template>

  <!-- Render block notes without generating a reference in the flow. -->
  <xsl:template match="tei:back/tei:note | tei:div/tei:note | tei:div0/tei:note | tei:div1/tei:note | tei:div2/tei:note | tei:div3/tei:note | tei:div4/tei:note | tei:front/tei:note | tei:sp/tei:note">
    <xsl:choose>
      <xsl:when test="not(tei:p|tei:div)">
        <p>
          <xsl:call-template name="atts"/>
          <xsl:apply-templates/>
        </p>
      </xsl:when>
      <xsl:otherwise>
        <div>
          <xsl:call-template name="atts"/>
          <xsl:apply-templates/>
        </div>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Render notes already collected in a separate source division. -->
  <xsl:template match="tei:div[@type='notes']/tei:note" priority="5">
    <xsl:call-template name="note"/>
  </xsl:template>

  <!-- Render a numbered citation and its bibliographical reference. -->
  <xsl:template match="tei:p//tei:cit[@n]">
    <span>
      <xsl:call-template name="atts">
        <xsl:with-param name="class">cit_n</xsl:with-param>
      </xsl:call-template>
      <xsl:for-each select="*">
        <xsl:choose>
          <xsl:when test="self::tei:bibl"/>
          <xsl:otherwise>
            <xsl:text> </xsl:text>
            <xsl:apply-templates select="."/>
          </xsl:otherwise>
        </xsl:choose>
      </xsl:for-each>
      <xsl:variable name="id">
        <xsl:call-template name="id"/>
      </xsl:variable>
      <a class="noteref" href="#{$id}" name="_{$id}" role="doc-noteref" data-noindex="">
        <xsl:value-of select="@n"/>
      </a>
      <span class="listBibl">
        <xsl:apply-templates select="tei:bibl"/>
      </span>
    </span>
  </xsl:template>


  <!-- ========================================================
       04. Principal readings
       Discard the apparatus, including variants, without altering the selected reading.
       ======================================================== -->
  <!-- Render the principal reading, or the first reading when no lemma is supplied. -->
  <xsl:template match="tei:app">
    <xsl:apply-templates select="(
      tei:lem[1]
      | (tei:rdg | tei:rdgGrp//tei:rdg)[1][not(current()/tei:lem)]
    )/node()"/>
  </xsl:template>

  <!-- Collect notes only from the displayed reading. -->
  <xsl:template match="tei:app" mode="fn">
    <xsl:apply-templates select="(
      tei:lem[1]
      | (tei:rdg | tei:rdgGrp//tei:rdg)[1][not(current()/tei:lem)]
    )/node()" mode="fn"/>
  </xsl:template>

  <!-- Use the same reading in titles and headings. -->
  <xsl:template match="tei:app" mode="title">
    <xsl:apply-templates select="(
      tei:lem[1]
      | (tei:rdg | tei:rdgGrp//tei:rdg)[1][not(current()/tei:lem)]
    )/node()" mode="title"/>
  </xsl:template>


  <!-- ========================================================
       05. Editorial interventions
       Keep corrections and expansions; no critical apparatus is generated.
       ======================================================== -->
  <!-- Display the chosen reading; retain the rejected reading as a tooltip. Abbreviation expansions preserve the abbreviation as the lemma. -->
  <xsl:template match="tei:choice | tei:subst">
    <xsl:choose>
      <xsl:when test="tei:orig and tei:reg">
        <span>
          <xsl:call-template name="atts"/>
          <xsl:attribute name="title">
            <xsl:if test="*/@source">
              <xsl:value-of select="*/@source"/>
              <xsl:text> : </xsl:text>
            </xsl:if>
            <xsl:apply-templates select="tei:orig" mode="title"/>
          </xsl:attribute>
          <xsl:apply-templates select="tei:reg/node()"/>
        </span>
      </xsl:when>
      <xsl:when test="tei:sic and tei:corr">
        <span>
          <xsl:call-template name="atts"/>
          <xsl:attribute name="title">
            <xsl:if test="*/@source">
              <xsl:value-of select="*/@source"/>
              <xsl:text> : </xsl:text>
            </xsl:if>
            <xsl:apply-templates select="tei:sic" mode="title"/>
          </xsl:attribute>
          <xsl:apply-templates select="tei:corr/node()"/>
        </span>
      </xsl:when>
      <xsl:when test="tei:add and tei:del">
        <span>
          <xsl:call-template name="atts"/>
          <xsl:attribute name="title">
            <xsl:if test="*/@source">
              <xsl:value-of select="*/@source"/>
              <xsl:text> : </xsl:text>
            </xsl:if>
            <xsl:apply-templates select="tei:del" mode="title"/>
          </xsl:attribute>
          <xsl:apply-templates select="tei:add/node()"/>
        </span>
      </xsl:when>
      <xsl:when test="tei:abbr and tei:expan">
        <xsl:call-template name="semantic-data">
          <xsl:with-param name="value" select="normalize-space(tei:abbr[1])"/>
          <xsl:with-param name="content"><xsl:apply-templates select="tei:expan/node()"/></xsl:with-param>
        </xsl:call-template>
      </xsl:when>
      <xsl:otherwise>
        <span>
          <xsl:call-template name="atts"/>
          <xsl:apply-templates select="*"/>
        </span>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Render an abbreviation. -->
  <xsl:template match="tei:abbr">
    <abbr>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </abbr>
  </xsl:template>

  <!-- Mark an explicit expansion with brackets. -->
  <xsl:template match="tei:expan">
    <xsl:text>[</xsl:text>
    <xsl:apply-templates/>
    <xsl:text>]</xsl:text>
  </xsl:template>

  <!-- Mark a silent expansion as inserted text. -->
  <xsl:template match="tei:ex">
    <ins>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </ins>
  </xsl:template>

  <!-- Render an insertion. -->
  <xsl:template match="tei:add">
    <ins>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </ins>
  </xsl:template>

  <!-- Render a deletion. -->
  <xsl:template match="tei:del">
    <del>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </del>
  </xsl:template>

  <!-- Render a corrected or regularized reading when displayed explicitly. -->
  <xsl:template match="tei:choice/tei:corr | tei:reg | tei:choice[tei:abbr]/tei:expan">
    <ins>
      <xsl:call-template name="atts"/>
      <xsl:if test="preceding-sibling::*">
        <xsl:text> </xsl:text>
      </xsl:if>
      <xsl:apply-templates/>
    </ins>
  </xsl:template>

  <!-- Render a rejected reading when displayed explicitly. -->
  <xsl:template match="tei:choice/tei:sic | tei:choice/tei:abbr | tei:orig">
    <del>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </del>
  </xsl:template>

  <!-- Mark supplied text inside a choice. -->
  <xsl:template match="tei:choice/tei:supplied">
    <ins>
      <xsl:choose>
        <xsl:when test="@source">
          <xsl:call-template name="atts">
            <xsl:with-param name="class">tipshow</xsl:with-param>
          </xsl:call-template>
        </xsl:when>
        <xsl:otherwise>
          <xsl:call-template name="atts"/>
        </xsl:otherwise>
      </xsl:choose>
      <xsl:text>[</xsl:text>
      <xsl:apply-templates/>
      <xsl:text>]</xsl:text>
    </ins>
  </xsl:template>

  <!-- Mark editorially supplied text with brackets. -->
  <xsl:template match="tei:supplied">
    <xsl:choose>
      <xsl:when test="not(../tei:w)"/>
      <xsl:when test="preceding-sibling::*[1][self::tei:w]">
        <xsl:text> </xsl:text>
      </xsl:when>
    </xsl:choose>
    <xsl:text>[</xsl:text>
    <xsl:apply-templates/>
    <xsl:text>]</xsl:text>
  </xsl:template>

  <!-- Mark surplus text with parentheses. -->
  <xsl:template match="tei:surplus">
    <xsl:text>(</xsl:text>
    <xsl:apply-templates/>
    <xsl:text>)</xsl:text>
  </xsl:template>

  <!-- Render an interpretative annotation. -->
  <xsl:template match="tei:interp">
    <span>
      <xsl:call-template name="atts"/>
      <xsl:apply-templates/>
    </span>
  </xsl:template>

  <!-- Mark an uncertain reading. -->
  <xsl:template match="tei:unclear">
    <xsl:apply-templates/>
    <xsl:text> [?] </xsl:text>
  </xsl:template>

  <!-- Render a lacuna, retaining any explicit extent. -->
  <xsl:template match="tei:gap">
    <span class="gap">
      <xsl:choose>
        <xsl:when test="not(../tei:w)"/>
        <xsl:when test="preceding-sibling::*[1][self::tei:w]">
          <xsl:text> </xsl:text>
        </xsl:when>
      </xsl:choose>
      <xsl:text>[</xsl:text>
      <xsl:choose>
        <xsl:when test="@extent and not(text())">
          <xsl:value-of select="substring('........................................................................................................', 1, @extent)"/>
        </xsl:when>
        <xsl:when test="@reason">…</xsl:when>
        <xsl:when test=". != ''">
          <xsl:apply-templates/>
        </xsl:when>
        <xsl:otherwise>…</xsl:otherwise>
      </xsl:choose>
      <xsl:text>]</xsl:text>
    </span>
  </xsl:template>

  <!-- Mark damaged text with brackets. -->
  <xsl:template match="tei:damage">
    <span>
      <xsl:call-template name="atts"/>
      <xsl:text>[</xsl:text>
      <xsl:apply-templates/>
      <xsl:text>]</xsl:text>
    </span>
  </xsl:template>

  <!-- Render the source of an editorial intervention in a title. -->
  <xsl:template match="@source" mode="title">
    <xsl:text> : </xsl:text>
    <xsl:call-template name="anchors">
      <xsl:with-param name="anchors" select="."/>
    </xsl:call-template>
  </xsl:template>

  <!-- Render the reason for an editorial intervention in a title. -->
  <xsl:template match="@reason" mode="title">
    <xsl:text>, </xsl:text>
    <xsl:value-of select="."/>
  </xsl:template>

</xsl:transform>

